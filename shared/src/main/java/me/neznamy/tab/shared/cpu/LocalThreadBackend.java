package me.neznamy.tab.shared.cpu;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import me.neznamy.tab.shared.TAB;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Default {@link TaskBackend} implementation hosting a local single threaded
 * scheduled executor, preserving TAB's original behaviour on platforms which
 * permit plugins to own threads.
 */
public class LocalThreadBackend implements TaskBackend {

    /** Timeout for finishing tasks when shutting down thread executor */
    private static final int SHUTDOWN_TIMEOUT = 5000;

    private final String threadName;
    private final ScheduledExecutorService executor;

    /**
     * Constructs new instance and starts a new single threaded executor.
     *
     * @param   threadName
     *          Name of the created thread
     */
    public LocalThreadBackend(@NotNull String threadName) {
        this.threadName = threadName;
        executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactoryBuilder().setNameFormat(threadName).build());
    }

    @Override
    public void execute(@NotNull Runnable task) {
        if (executor.isShutdown()) return;
        executor.execute(task);
    }

    @Override
    public void executeLater(@NotNull Runnable task, long delayMs) {
        if (executor.isShutdown()) return;
        executor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public void repeatTask(@NotNull Runnable task, long intervalMs) {
        if (executor.isShutdown()) return;
        executor.scheduleAtFixedRate(task, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public boolean isShutdown() {
        return executor.isShutdown();
    }

    @Override
    public void shutdown() {
        long time = System.currentTimeMillis();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_TIMEOUT, TimeUnit.MILLISECONDS)) {
                List<Runnable> cancelledTasks = executor.shutdownNow();
                TAB.getInstance().getErrorManager().printError("Soft shutdown of thread " + threadName + " exceeded time limit of " + SHUTDOWN_TIMEOUT +
                        "ms, forcing shutdown. This may cause issues. Cancelling " + cancelledTasks.size() + " tasks.", null);
            }
            if (!executor.awaitTermination(SHUTDOWN_TIMEOUT, TimeUnit.MILLISECONDS)) {
                TAB.getInstance().getErrorManager().printError("Hard shutdown of thread " + threadName + " exceeded time limit of " + SHUTDOWN_TIMEOUT +
                        "ms. This may cause issues.", null);
            }
        } catch (InterruptedException ignored) {
            // Shutdown successful
            TAB.getInstance().debug("Thread " + threadName + " shutdown in " + (System.currentTimeMillis() - time) + "ms");
        }
    }
}
