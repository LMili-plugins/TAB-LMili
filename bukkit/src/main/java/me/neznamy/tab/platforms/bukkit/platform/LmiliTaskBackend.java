package me.neznamy.tab.platforms.bukkit.platform;

import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.cpu.TaskBackend;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * LMili {@link TaskBackend} that reproduces TAB's original single threaded
 * executor semantics without owning a thread.
 *
 * <h3>Why this shape</h3>
 * <p>TAB's internal model is "producers submit into a per-thread queue, a
 * dedicated thread drains the queue serially". Its own executor never runs a
 * submitted task inline &mdash; submission and execution are strictly
 * separated. That separation matters on LMili: if {@code execute} were run
 * inline (which is exactly what {@code BukkitSchedulerBridge} does for
 * {@code runTask} when called from the global tick thread), one refresh pass
 * would recursively expand into thousands of nested executions inside a single
 * global tick, starving the tick and hanging the login sequence.</p>
 *
 * <p>So every submission here only enqueues, and a single heartbeat owned by
 * the legacy scheduler bridge (one periodic task on the global tick thread)
 * drains all registered backends. This keeps TAB's serial, non-overlapping
 * execution while bounding how much of a tick any single drain may consume.</p>
 */
public class LmiliTaskBackend implements TaskBackend {

    /** One tick in milliseconds, matching LMili's 20 TPS model. */
    private static final long TICK_MS = 50L;

    /** Upper bound for the work done by one heartbeat, leaving the rest for the server. */
    private static final long DRAIN_BUDGET_NS = 35_000_000L;

    /** Smallest accepted repeating interval; mirrors TAB's own minimum refresh interval. */
    private static final long MIN_INTERVAL_MS = TICK_MS;

    /** Live backends drained by the shared heartbeat. */
    private static final List<LmiliTaskBackend> INSTANCES = new CopyOnWriteArrayList<>();

    /** Shared heartbeat task handle, started lazily and cancelled when the last backend goes away. */
    private static BukkitTask heartbeat;

    private final String name;
    private final JavaPlugin plugin;

    /** Tasks submitted for immediate execution. Drained in FIFO order. */
    private final ArrayDeque<Runnable> immediate = new ArrayDeque<>();

    /** One shot tasks waiting for their deadline. */
    private final List<Delayed> delayed = new ArrayList<>();

    /** Repeating tasks rescheduled after each run, so slow rounds never overlap. */
    private final List<Repeating> repeating = new ArrayList<>();

    private volatile boolean shutdown;

    /**
     * Constructs new instance and joins the shared heartbeat.
     *
     * @param   name
     *          Logical thread name, kept for diagnostics
     * @param   plugin
     *          Plugin instance owning this backend
     */
    public LmiliTaskBackend(@NotNull String name, @NotNull JavaPlugin plugin) {
        this.name = name;
        this.plugin = plugin;
        INSTANCES.add(this);
        startHeartbeat();
    }

    // ---- submission (never executes inline) ---------------------------------

    @Override
    public void execute(@NotNull Runnable task) {
        if (shutdown) return;
        synchronized (this) {
            immediate.addLast(task);
        }
    }

    @Override
    public void executeLater(@NotNull Runnable task, long delayMs) {
        if (shutdown) return;
        long at = System.nanoTime() + Math.max(0L, delayMs) * 1_000_000L;
        synchronized (this) {
            delayed.add(new Delayed(at, task));
        }
    }

    @Override
    public void repeatTask(@NotNull Runnable task, long intervalMs) {
        if (shutdown) return;
        long interval = Math.max(MIN_INTERVAL_MS, intervalMs);
        synchronized (this) {
            repeating.add(new Repeating(task, interval, System.nanoTime() + interval * 1_000_000L));
        }
    }

    // ---- lifecycle ---------------------------------------------------------

    @Override
    public boolean isShutdown() {
        return shutdown;
    }

    @Override
    public void shutdown() {
        if (shutdown) return;
        shutdown = true;
        synchronized (this) {
            immediate.clear();
            delayed.clear();
            repeating.clear();
        }
        INSTANCES.remove(this);
        stopHeartbeatIfIdle();
    }

    // ---- heartbeat ---------------------------------------------------------

    /**
     * Starts the shared heartbeat on the first backend. Registered through the
     * legacy Bukkit scheduler, which LMili bridges onto its global tick thread.
     */
    private void startHeartbeat() {
        if (heartbeat != null && !heartbeat.isCancelled()) {
            return;
        }
        synchronized (LmiliTaskBackend.class) {
            if (heartbeat != null && !heartbeat.isCancelled()) {
                return;
            }
            heartbeat = Bukkit.getScheduler().runTaskTimer(plugin, LmiliTaskBackend::onHeartbeat, 1L, 1L);
        }
    }

    private void stopHeartbeatIfIdle() {
        if (!INSTANCES.isEmpty()) {
            return;
        }
        synchronized (LmiliTaskBackend.class) {
            if (!INSTANCES.isEmpty()) {
                return;
            }
            if (heartbeat != null) {
                heartbeat.cancel();
                heartbeat = null;
            }
        }
    }

    /**
     * Heartbeat entry point, executed once per tick on the global tick thread.
     * Drains every live backend within a shared budget; whatever does not fit
     * stays queued for the next tick instead of overrunning the tick.
     */
    private static void onHeartbeat() {
        long deadline = System.nanoTime() + DRAIN_BUDGET_NS;
        for (LmiliTaskBackend backend : INSTANCES) {
            if (backend.shutdown) continue;
            backend.drain(deadline);
            if (System.nanoTime() >= deadline) {
                return;
            }
        }
    }

    /**
     * Runs this backend's due work until the shared deadline is reached.
     *
     * @param   deadline
     *          Absolute nanoTime budget shared by the whole heartbeat
     */
    private void drain(long deadline) {
        while (!shutdown) {
            Runnable task = pollTask(System.nanoTime());
            if (task == null) {
                return;
            }
            runSafely(task);
            if (System.nanoTime() >= deadline) {
                return;
            }
        }
    }

    /**
     * Returns the next runnable task whose time has come, or {@code null}.
     * Immediate tasks win over delayed ones, which win over repeating ones.
     *
     * @param   now
     *          Current time in nanoseconds
     * @return  Next task to run, or {@code null} if nothing is due
     */
    @Nullable
    private Runnable pollTask(long now) {
        synchronized (this) {
            Runnable next = immediate.pollFirst();
            if (next != null) {
                return next;
            }
            Iterator<Delayed> delayedIterator = delayed.iterator();
            while (delayedIterator.hasNext()) {
                Delayed entry = delayedIterator.next();
                if (entry.at <= now) {
                    delayedIterator.remove();
                    return entry.task;
                }
            }
            for (Repeating entry : repeating) {
                if (entry.next <= now) {
                    // Reschedule relative to the deadline: a round that ran late is not
                    // repeated in a burst, and a long pause does not cause catch-up runs.
                    entry.next = now + entry.interval * 1_000_000L;
                    return entry.task;
                }
            }
            return null;
        }
    }

    /**
     * Executes a task, keeping one failure from killing the heartbeat.
     *
     * @param   task
     *          Task to execute
     */
    private void runSafely(@NotNull Runnable task) {
        try {
            task.run();
        } catch (Throwable t) {
            try {
                TAB.getInstance().getErrorManager().taskThrewError(t);
            } catch (Throwable ignored) {
                // TAB is shutting down; nothing left to report to
            }
        }
    }

    @Override
    public String toString() {
        return "LmiliTaskBackend{" + name + "}";
    }

    /** A one shot task together with its deadline. */
    private static final class Delayed {

        private final long at;
        private final Runnable task;

        private Delayed(long at, @NotNull Runnable task) {
            this.at = at;
            this.task = task;
        }
    }

    /** A repeating task and its next scheduled run. Mutated only under the backend lock. */
    private static final class Repeating {

        private final Runnable task;
        private final long interval;
        private long next;

        private Repeating(@NotNull Runnable task, long interval, long next) {
            this.task = task;
            this.interval = interval;
            this.next = next;
        }
    }
}
