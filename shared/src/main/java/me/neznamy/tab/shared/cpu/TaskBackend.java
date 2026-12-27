package me.neznamy.tab.shared.cpu;

import org.jetbrains.annotations.NotNull;

/**
 * Task execution backend used by {@link ThreadExecutor}.
 *
 * <p>TAB historically ran its internal work on self-hosted single threaded
 * executors. That is fine on platforms which allow plugin owned threads, but
 * is forbidden on LMili, where every task must go through the server scheduler.
 * The backend abstracts the actual executor so that platforms can inject their
 * own implementation without touching any of the callers.</p>
 */
public interface TaskBackend {

    /**
     * Submits a task for immediate execution. Implementations that keep TAB's
     * original semantics execute tasks serially, one after another.
     *
     * @param   task
     *          Task to execute
     */
    void execute(@NotNull Runnable task);

    /**
     * Submits a task to be executed after the given delay.
     *
     * @param   task
     *          Task to execute
     * @param   delayMs
     *          Delay in milliseconds
     */
    void executeLater(@NotNull Runnable task, long delayMs);

    /**
     * Starts a repeating task with the given interval.
     *
     * @param   task
     *          Task to run periodically
     * @param   intervalMs
     *          Interval between runs in milliseconds
     */
    void repeatTask(@NotNull Runnable task, long intervalMs);

    /**
     * Returns whether this backend has been shut down.
     *
     * @return  {@code true} if shut down, {@code false} otherwise
     */
    boolean isShutdown();

    /**
     * Shuts the backend down, cancelling / dropping pending tasks.
     */
    void shutdown();
}
