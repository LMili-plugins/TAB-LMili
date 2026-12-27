package me.neznamy.tab.shared.cpu;

import org.jetbrains.annotations.NotNull;

import java.util.function.Function;

/**
 * Registry holding the factory used by {@link ThreadExecutor} to create its
 * {@link TaskBackend}. Defaults to {@link LocalThreadBackend}; LMili registers
 * its own factory at platform construction time.
 */
public final class TaskBackends {

    /** Factory creating the backend for a given thread name */
    private static volatile Function<String, TaskBackend> factory = LocalThreadBackend::new;

    private TaskBackends() {
    }

    /**
     * Registers a custom backend factory, replacing the default local one.
     * Called once by the platform before any executor is created.
     *
     * @param   backendFactory
     *          Factory mapping thread name to backend instance
     */
    public static void register(@NotNull Function<String, TaskBackend> backendFactory) {
        factory = backendFactory;
    }

    /**
     * Creates a new backend for the given thread name.
     *
     * @param   name
     *          Thread name
     * @return  New backend instance
     */
    @NotNull
    public static TaskBackend create(@NotNull String name) {
        return factory.apply(name);
    }
}
