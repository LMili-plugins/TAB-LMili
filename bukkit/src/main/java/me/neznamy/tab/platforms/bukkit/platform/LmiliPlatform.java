package me.neznamy.tab.platforms.bukkit.platform;

import lombok.NonNull;
import lombok.SneakyThrows;
import me.clip.placeholderapi.PlaceholderAPI;
import me.neznamy.tab.shared.TabConstants;
import me.neznamy.tab.shared.chat.TabTextColor;
import me.neznamy.tab.shared.chat.component.TabTextComponent;
import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.cpu.TaskBackends;
import me.neznamy.tab.shared.cpu.TimedCaughtTask;
import me.neznamy.tab.shared.data.World;
import me.neznamy.tab.shared.placeholders.types.PlayerPlaceholderImpl;
import me.neznamy.tab.shared.platform.LineOfSightCheck;
import me.neznamy.tab.platforms.bukkit.BukkitTabCommand;

import me.neznamy.tab.shared.platform.TabPlayer;
import fun.bm.mili.api.Mili;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Method;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * Platform override for LMili.
 *
 * <p>LMili shares Folia's region based threading model but replaces the Folia
 * scheduler API with its own {@code Mili} entry point, therefore this class
 * mirrors {@link FoliaPlatform}'s behaviour while routing entity bound work
 * through {@link Mili#scheduler()} instead of Folia's reflective schedulers.</p>
 */
public class LmiliPlatform extends BukkitPlatform {

    /** Plugin instance, kept because the parent field is private. */
    private final JavaPlugin ownPlugin;

    /** Location overload avoids accessing a target entity from the viewer's region. */
    private final Method hasLineOfSightLocation;

    private final AtomicBoolean lineOfSightErrorLogged = new AtomicBoolean();

    /** Ticks to wait for LMili's deferred command registration before giving up (10 seconds). */
    private static final int COMMAND_REGISTRATION_ATTEMPTS = 200;

    /**
     * Constructs new instance with given plugin.
     *
     * @param   plugin
     *          Plugin
     */
    @SneakyThrows
    @SuppressWarnings("JavaReflectionMemberAccess")
    public LmiliPlatform(@NotNull JavaPlugin plugin) {
        super(plugin);
        ownPlugin = plugin;
        hasLineOfSightLocation = Player.class.getMethod("hasLineOfSight", Location.class);
        TaskBackends.register(name -> new LmiliTaskBackend(name, plugin));
    }

    /**
     * {@inheritDoc}
     *
     * <p>LMili defers {@code plugin.yml} command registration: Paper's loader no longer
     * runs it while the plugin is being enabled, it is queued in
     * {@code CommandRegistrationDispatcher} and flushed onto the global tick thread once
     * the unified scheduler is ready. As a result {@link Bukkit#getPluginCommand(String)}
     * returns {@code null} during {@code onEnable}, which made TAB give up and leave the
     * command unregistered. Instead, retry on each tick until the command shows up.</p>
     */
    @Override
    public void registerCommand() {
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicReference<BukkitTask> handle = new AtomicReference<>();
        handle.set(Bukkit.getScheduler().runTaskTimer(ownPlugin, () -> {
            PluginCommand command = Bukkit.getPluginCommand(getCommand());
            if (command == null) {
                if (attempts.incrementAndGet() < COMMAND_REGISTRATION_ATTEMPTS) {
                    return;
                }
                cancel(handle);
                logWarn(new TabTextComponent("Failed to register command, is it defined in plugin.yml?", TabTextColor.RED));
                return;
            }
            BukkitTabCommand cmd = new BukkitTabCommand();
            command.setExecutor(cmd);
            command.setTabCompleter(cmd);
            cancel(handle);
        }, 1L, 1L));
    }

    private void cancel(@NotNull AtomicReference<BukkitTask> handle) {
        BukkitTask task = handle.get();
        if (task != null) {
            task.cancel();
        }
    }

    @Override
    public void loadPlayers() {
        super.loadPlayers();

        // LMili, much like Folia, does not reliably fire PlayerChangedWorldEvent
        TAB.getInstance().getCpu().getProcessingThread().repeatTask(new TimedCaughtTask(TAB.getInstance().getCpu(), ()  -> {
            for (TabPlayer player : TAB.getInstance().getOnlinePlayers()) {
                World actualWorld = World.byName(((Player) player.getPlayer()).getWorld().getName());
                if (player.world != actualWorld) {
                    TAB.getInstance().getFeatureManager().onWorldChange(player.getUniqueId(), actualWorld);
                }
            }
        }, "LMili compatibility", "Refreshing world"), 100);
    }

    @Override
    public void registerPlaceholders() {
        super.registerPlaceholders();
        DecimalFormat decimal2;
        DecimalFormatSymbols symbols = new DecimalFormatSymbols();
        symbols.setDecimalSeparator('.');
        decimal2 = new DecimalFormat("#.##", symbols);
        registerInternalSyncPlaceholder(TabConstants.Placeholder.MSPT, p -> decimal2.format(Bukkit.getAverageTickTime()));
        registerInternalSyncPlaceholder(TabConstants.Placeholder.TPS, p -> decimal2.format(Math.min(20, Bukkit.getTPS()[0])));
    }

    @Override
    public void registerSyncPlaceholder(@NotNull String identifier) {
        String syncedPlaceholder = "%" + identifier.substring(6);
        PlayerPlaceholderImpl[] ppl = new PlayerPlaceholderImpl[1];
        ppl[0] = TAB.getInstance().getPlaceholderManager().registerPlayerPlaceholder(identifier, p -> {
            runSync((Entity) p.getPlayer(), () -> {
                long time = System.nanoTime();
                String output = isPlaceholderAPI() ? PlaceholderAPI.setPlaceholders((Player) p.getPlayer(), syncedPlaceholder) : identifier;
                long totalTime =  System.nanoTime()-time;
                TAB.getInstance().getCPUManager().addPlaceholderTime(identifier, totalTime);
                TAB.getInstance().getCpu().addTime(TAB.getInstance().getPlaceholderManager().getFeatureName(), TabConstants.CpuUsageCategory.PLACEHOLDER_REQUEST, totalTime);
                TAB.getInstance().getCPUManager().runTask(() -> ppl[0].updateValue(p, output)); // To ensure player is loaded
            });
            return null;
        });
    }

    private void registerInternalSyncPlaceholder(@NonNull String identifier, @NonNull Function<TabPlayer, String> function) {
        PlayerPlaceholderImpl[] ppl = new PlayerPlaceholderImpl[1];
        ppl[0] = TAB.getInstance().getPlaceholderManager().registerPlayerPlaceholder(identifier, p -> {
            runSync((Entity) p.getPlayer(), () -> {
                long time = System.nanoTime();
                String output = function.apply((TabPlayer) p);
                long totalTime =  System.nanoTime()-time;
                TAB.getInstance().getCPUManager().addPlaceholderTime(identifier, totalTime);
                TAB.getInstance().getCpu().addTime(TAB.getInstance().getPlaceholderManager().getFeatureName(), TabConstants.CpuUsageCategory.PLACEHOLDER_REQUEST, totalTime);
                TAB.getInstance().getCPUManager().runTask(() -> ppl[0].updateValue(p, output)); // To ensure player is loaded
            });
            return null;
        });
    }

    /**
     * Overriding to avoid retrieving MSPT from a non tick thread, which LMili
     * does not allow. The value is exposed by the internal sync placeholder instead.
     *
     * @return  -1
     */
    @Override
    public double getMSPT() {
        return -1;
    }

    /**
     * Overriding to avoid retrieving TPS from a non tick thread, which LMili
     * does not allow. The value is exposed by the internal sync placeholder instead.
     *
     * @return  -1
     */
    @Override
    public double getTPS() {
        return -1;
    }

    /**
     * Runs task using the entity bound LMili scheduler.
     *
     * @param   entity
     *          entity to run task for
     * @param   task
     *          Task to run
     */
    @Override
    public void runSync(@NotNull Entity entity, @NotNull Runnable task) {
        if (!getPlugin().isEnabled()) return; // Server shutdown, no one cares anymore
        try {
            Mili.scheduler().forEntity(entity).run(ctx -> task.run());
        } catch (Throwable t) {
            TAB.getInstance().getErrorManager().taskThrewError(t);
        }
    }

    /**
     * Captures target positions on their owning regions, then ray traces from each viewer's
     * owning region. No target entity is read while running a viewer's check.
     */
    @Override
    public void requestLineOfSight(@NotNull List<LineOfSightCheck> checks, @NotNull Consumer<boolean[]> callback) {
        boolean[] visible = new boolean[checks.size()];
        if (checks.isEmpty() || !getPlugin().isEnabled()) {
            callback.accept(visible);
            return;
        }

        Map<TabPlayer, CompletableFuture<Location>> targetLocations = new IdentityHashMap<>();
        for (LineOfSightCheck check : checks) {
            targetLocations.computeIfAbsent(check.getTarget(), target -> {
                CompletableFuture<Location> location = new CompletableFuture<>();
                scheduleEntity((Player) target.getPlayer(), () -> {
                    try {
                        Player player = (Player) target.getPlayer();
                        location.complete(player.isOnline() ? player.getEyeLocation() : null);
                    } catch (RuntimeException e) {
                        location.complete(null);
                        logLineOfSightError(e);
                    }
                }, () -> location.complete(null));
                return location;
            });
        }

        CompletableFuture.allOf(targetLocations.values().toArray(new CompletableFuture[0])).whenComplete((ignored, error) -> {
            Map<TabPlayer, List<Integer>> checksByViewer = new IdentityHashMap<>();
            for (int i = 0; i < checks.size(); i++) {
                checksByViewer.computeIfAbsent(checks.get(i).getViewer(), viewer -> new ArrayList<>()).add(i);
            }

            List<CompletableFuture<Void>> viewerTasks = new ArrayList<>(checksByViewer.size());
            for (Map.Entry<TabPlayer, List<Integer>> entry : checksByViewer.entrySet()) {
                CompletableFuture<Void> finished = new CompletableFuture<>();
                viewerTasks.add(finished);
                scheduleEntity((Player) entry.getKey().getPlayer(), () -> {
                    try {
                        Player viewer = (Player) entry.getKey().getPlayer();
                        if (viewer.isOnline()) {
                            for (int index : entry.getValue()) {
                                Location target = targetLocations.get(checks.get(index).getTarget()).getNow(null);
                                if (target == null || target.getWorld() != viewer.getWorld()) continue;
                                try {
                                    visible[index] = (boolean) hasLineOfSightLocation.invoke(viewer, target);
                                } catch (ReflectiveOperationException | RuntimeException e) {
                                    visible[index] = false;
                                    logLineOfSightError(e);
                                }
                            }
                        }
                    } catch (RuntimeException e) {
                        for (int index : entry.getValue()) visible[index] = false;
                        logLineOfSightError(e);
                    } finally {
                        finished.complete(null);
                    }
                }, () -> finished.complete(null));
            }
            CompletableFuture.allOf(viewerTasks.toArray(new CompletableFuture[0]))
                    .whenComplete((done, failure) -> callback.accept(visible));
        });
    }

    /**
     * Schedules a task on the player's owning region.
     *
     * @param   player
     *          player whose region owns the task
     * @param   task
     *          task to run
     * @param   retired
     *          fallback if the entity is no longer valid
     */
    private void scheduleEntity(@NotNull Player player, @NotNull Runnable task, @NotNull Runnable retired) {
        if (!getPlugin().isEnabled()) {
            retired.run();
            return;
        }
        try {
            Mili.scheduler().forEntity(player).run(ctx -> task.run());
        } catch (Throwable t) {
            retired.run();
            logLineOfSightError(t);
        }
    }

    private void logLineOfSightError(@NotNull Throwable error) {
        if (lineOfSightErrorLogged.compareAndSet(false, true)) {
            getPlugin().getLogger().log(Level.WARNING, "Unable to check opaque nametag line of sight on LMili", error);
        }
    }

}
