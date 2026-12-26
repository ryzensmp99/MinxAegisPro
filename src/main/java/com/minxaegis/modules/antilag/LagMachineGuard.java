package com.minxaegis.modules.antilag;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class LagMachineGuard implements Listener, SecurityModule {
    private static final class ChunkRate {
        long windowStartMs;
        int redstoneCount;
        int pistonCount;
    }

    private final MinxAegisPro plugin;
    private final Cache<Long, ChunkRate> chunkRates;
    private final Cache<Long, Long> incidentCooldowns;
    private volatile boolean enabled;
    private BukkitTask scanTask;
    private int scanCursor = 0;

    public LagMachineGuard(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.chunkRates = Caffeine.newBuilder()
                .maximumSize(plugin.getConfigManager().getCacheMaxEntries())
                .expireAfterAccess(1, TimeUnit.MINUTES)
                .build();
        this.incidentCooldowns = Caffeine.newBuilder()
                .maximumSize(1024)
                .expireAfterWrite(5, TimeUnit.SECONDS)
                .build();
        plugin.getPerfMonitor().registerCacheSizeSupplier(chunkRates::estimatedSize);
    }

    @Override
    public String getId() {
        return "lag-machine-guard";
    }

    @Override
    public String getName() {
        return "LagMachineGuard";
    }

    @Override
    public String getDescription() {
        return "Detects redstone clocks, piston spam & entity lag machines with tick-budgeted scanning.";
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        plugin.getConfigManager().setModuleEnabled(getId(), enabled);
        if (enabled) {
            onEnable();
        } else {
            onDisable();
        }
    }

    @Override
    public void onEnable() {
        if (scanTask != null) {
            scanTask.cancel();
        }
        if (!enabled) {
            return;
        }
        int interval = plugin.getConfigManager().getChunkScanIntervalTicks();
        scanTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickBudgetedScan, interval, interval);
    }

    @Override
    public void onDisable() {
        if (scanTask != null) {
            scanTask.cancel();
            scanTask = null;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRedstone(BlockRedstoneEvent event) {
        if (!enabled || (event.getOldCurrent() == 0 && event.getNewCurrent() == 0)) {
            return;
        }
        long start = System.nanoTime();
        try {
            Location loc = event.getBlock().getLocation();
            long key = chunkKey(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
            ChunkRate rate = chunkRates.get(key, k -> new ChunkRate());
            long now = System.currentTimeMillis();
            if (now - rate.windowStartMs >= 1000L) {
                rate.windowStartMs = now;
                rate.redstoneCount = 1;
                rate.pistonCount = 0;
            } else {
                rate.redstoneCount++;
                int max = plugin.getConfigManager().getMaxRedstonePulsesPerSec();
                if (rate.redstoneCount > max) {
                    event.setNewCurrent(0);
                    triggerLagRollback(key, "LagMachine-RedstoneClock", loc, "pulses/s=" + rate.redstoneCount);
                }
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!enabled) {
            return;
        }
        checkPiston(event.getBlock().getLocation(), () -> event.setCancelled(true));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!enabled) {
            return;
        }
        checkPiston(event.getBlock().getLocation(), () -> event.setCancelled(true));
    }

    private void checkPiston(Location loc, Runnable cancelAction) {
        long start = System.nanoTime();
        try {
            long key = chunkKey(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
            ChunkRate rate = chunkRates.get(key, k -> new ChunkRate());
            long now = System.currentTimeMillis();
            if (now - rate.windowStartMs >= 1000L) {
                rate.windowStartMs = now;
                rate.pistonCount = 1;
                rate.redstoneCount = 0;
            } else {
                rate.pistonCount++;
                if (rate.pistonCount > plugin.getConfigManager().getMaxPistonEventsPerSec()) {
                    cancelAction.run();
                    triggerLagRollback(key, "LagMachine-PistonSpam", loc, "pistons/s=" + rate.pistonCount);
                }
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntitySpawn(EntitySpawnEvent event) {
        if (!enabled) {
            return;
        }
        Entity entity = event.getEntity();
        if (!(entity instanceof Minecart || entity instanceof ArmorStand || entity instanceof TNTPrimed)) {
            return;
        }
        Chunk chunk = entity.getLocation().getChunk();
        int count = 0;
        for (Entity e : chunk.getEntities()) {
            if (e instanceof Minecart || e instanceof ArmorStand || e instanceof TNTPrimed) {
                count++;
            }
        }
        if (count >= plugin.getConfigManager().getMaxEntitiesPerChunk()) {
            event.setCancelled(true);
            long key = chunkKey(chunk.getX(), chunk.getZ());
            triggerLagRollback(key, "LagMachine-EntitySpam", entity.getLocation(), "entitiesInChunk=" + count);
        }
    }

    private void tickBudgetedScan() {
        if (!enabled) {
            return;
        }
        long start = System.nanoTime();
        try {
            List<Chunk> allLoaded = new ArrayList<>();
            for (World world : Bukkit.getWorlds()) {
                for (Chunk c : world.getLoadedChunks()) {
                    allLoaded.add(c);
                }
            }
            if (allLoaded.isEmpty()) {
                return;
            }
            int batch = Math.min(plugin.getConfigManager().getChunkScanBatch(), allLoaded.size());
            int maxEnt = plugin.getConfigManager().getMaxEntitiesPerChunk();
            for (int i = 0; i < batch; i++) {
                Chunk chunk = allLoaded.get((scanCursor++) % allLoaded.size());
                Entity[] entities = chunk.getEntities();
                if (entities.length > maxEnt) {
                    int lagEntities = 0;
                    Location sampleLoc = null;
                    for (Entity e : entities) {
                        if (e instanceof Minecart || e instanceof ArmorStand || e instanceof TNTPrimed) {
                            lagEntities++;
                            sampleLoc = e.getLocation();
                            if (lagEntities > maxEnt) {
                                e.remove();
                            }
                        }
                    }
                    if (lagEntities > maxEnt && sampleLoc != null) {
                        long key = chunkKey(chunk.getX(), chunk.getZ());
                        triggerLagRollback(key, "LagMachine-ChunkStack", sampleLoc, "stackedEntities=" + lagEntities);
                    }
                }
            }
            if (scanCursor > 100_000) {
                scanCursor = 0;
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    public void forceImmediateScan() {
        for (World world : Bukkit.getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                Entity[] entities = chunk.getEntities();
                if (entities.length > plugin.getConfigManager().getMaxEntitiesPerChunk()) {
                    int removed = 0;
                    Location sample = null;
                    for (Entity e : entities) {
                        if (e instanceof Minecart || e instanceof ArmorStand || e instanceof TNTPrimed) {
                            sample = e.getLocation();
                            e.remove();
                            removed++;
                        }
                    }
                    if (removed > 20 && sample != null) {
                        triggerLagRollback(chunkKey(chunk.getX(), chunk.getZ()), "ManualScan-Cleanup", sample, "removed=" + removed);
                    }
                }
            }
        }
    }

    private void triggerLagRollback(long chunkKey, String type, Location loc, String summary) {
        if (incidentCooldowns.getIfPresent(chunkKey) != null) {
            return;
        }
        incidentCooldowns.put(chunkKey, System.currentTimeMillis());
        plugin.getInstantRollbackEngine().handleIncidentAndRollback(type, loc, summary);
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
