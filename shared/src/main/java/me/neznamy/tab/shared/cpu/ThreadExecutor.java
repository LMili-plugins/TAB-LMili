package me.neznamy.tab.shared.cpu;

import org.jetbrains.annotations.NotNull;

/**
 * Thread executor for accepting tasks to execute them in a single threaded executor.
 * All tasks are try/catch-ed and might track CPU usage if needed.
 *
 * <p>The actual execution mechanism is provided by a {@link TaskBackend}, which
 * defaults to a local single threaded executor and is replaced by LMili's
 * scheduler backed implementation there.</p>
 */
public class ThreadExecutor {

    private final TaskBackend backend;

    /**
     * Constructs new instance using the backend registered by the platform.
     *
     * @param   threadName
     *          Name of the logical thread, used for backend naming / diagnostics
     */
    public ThreadExecutor(@NotNull String threadName) {
        backend = TaskBackends.create(threadName);
    }

    /**
     * Shuts the backend down.
     */
    public void shutdown() {
        backend.shutdown();
    }

    public void execute(@NotNull Runnable task) {
        if (backend.isShutdown()) return;
        backend.execute(new CaughtTask(task));
    }

    public void execute(@NotNull TimedCaughtTask task) {
        if (backend.isShutdown()) return;
        backend.execute(task);
    }

    public void executeLater(@NotNull TimedCaughtTask task, int delayMillis) {
        if (backend.isShutdown()) return;
        backend.executeLater(task, delayMillis);
    }

    /**
     * Starts a repeating task.
     *
     * @param   task
     *          Task to run periodically
     * @param   intervalMilliseconds
     *          How often should the task run
     */
    public void repeatTask(@NotNull TimedCaughtTask task, int intervalMilliseconds) {
        if (backend.isShutdown()) return;
        backend.repeatTask(task, intervalMilliseconds);
    }
}
