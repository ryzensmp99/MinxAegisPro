package com.minxaegis.modules.antilag;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import com.minxaegis.database.DatabaseManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class InstantRollbackEngine implements Listener, SecurityModule {
    public record BlockSnapshot(String world, int x, int y, int z, Material prevMaterial, String prevBlockData,
                                UUID actorUuid, String actorName, long timestamp) {
    }

    private static final Set<Material> CONTRAPTION_MATERIALS = Set.of(
            Material.REDSTONE_WIRE, Material.REPEATER, Material.COMPARATOR, Material.OBSERVER,
            Material.PISTON, Material.STICKY_PISTON, Material.SLIME_BLOCK, Material.HONEY_BLOCK,
            Material.TNT, Material.DISPENSER, Material.DROPPER, Material.HOPPER,
            Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL,
            Material.REDSTONE_BLOCK, Material.REDSTONE_TORCH, Material.REDSTONE_WALL_TORCH, Material.LEVER
    );

    private final MinxAegisPro plugin;
    private final Cache<Long, Deque<BlockSnapshot>> chunkSnapshots;
    private volatile boolean enabled;

    public InstantRollbackEngine(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.chunkSnapshots = Caffeine.newBuilder()
                .maximumSize(plugin.getConfigManager().getCacheMaxEntries())
                .expireAfterWrite(10, TimeUnit.MINUTES)
                .build();
        plugin.getPerfMonitor().registerCacheSizeSupplier(chunkSnapshots::estimatedSize);
    }

    @Override
    public String getId() {
        return "instant-rollback";
    }

    @Override
    public String getName() {
        return "InstantRollbackEngine";
    }

    @Override
    public String getDescription() {
        return "Ring-buffer block snapshots with 1-2s instant rollback and builder auto-ban.";
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        plugin.getConfigManager().setModuleEnabled(getId(), enabled);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (!enabled) {
            return;
        }
        Block block = event.getBlockPlaced();
        BlockState prev = event.getBlockReplacedState();
        Player player = event.getPlayer();

        long chunkKey = chunkKey(block.getX() >> 4, block.getZ() >> 4);
        Deque<BlockSnapshot> deque = chunkSnapshots.get(chunkKey, k -> new ArrayDeque<>(128));
        synchronized (deque) {
            if (deque.size() >= 256) {
                deque.pollFirst();
            }
            deque.addLast(new BlockSnapshot(
                    block.getWorld().getName(),
                    block.getX(), block.getY(), block.getZ(),
                    prev.getType(),
                    prev.getBlockData().getAsString(),
                    player.getUniqueId(),
                    player.getName(),
                    System.currentTimeMillis()
            ));
        }
    }

    public void handleIncidentAndRollback(String incidentType, Location center, String summary) {
        if (center == null || center.getWorld() == null) {
            return;
        }
        World world = center.getWorld();
        String worldName = world.getName();
        int radius = plugin.getConfigManager().getRollbackRadius();
        int rSq = radius * radius;
        int minCx = (center.getBlockX() - radius) >> 4;
        int maxCx = (center.getBlockX() + radius) >> 4;
        int minCz = (center.getBlockZ() - radius) >> 4;
        int maxCz = (center.getBlockZ() + radius) >> 4;

        List<BlockSnapshot> toRestore = new ArrayList<>();
        Map<UUID, String> actors = new HashMap<>();
        Map<UUID, Integer> actorCounts = new HashMap<>();

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                Deque<BlockSnapshot> deque = chunkSnapshots.getIfPresent(chunkKey(cx, cz));
                if (deque == null) {
                    continue;
                }
                synchronized (deque) {
                    for (BlockSnapshot snap : deque) {
                        if (!snap.world().equals(worldName)) {
                            continue;
                        }
                        double dx = snap.x() - center.getBlockX();
                        double dy = snap.y() - center.getBlockY();
                        double dz = snap.z() - center.getBlockZ();
                        if (dx * dx + dy * dy + dz * dz <= rSq) {
                            toRestore.add(snap);
                            actors.put(snap.actorUuid(), snap.actorName());
                            actorCounts.merge(snap.actorUuid(), 1, Integer::sum);
                        }
                    }
                }
            }
        }

        UUID primaryActor = null;
        String primaryName = "Unknown";
        int bestCount = 0;
        for (Map.Entry<UUID, Integer> entry : actorCounts.entrySet()) {
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                primaryActor = entry.getKey();
                primaryName = actors.get(primaryActor);
            }
        }

        if (primaryActor != null && plugin.getConfigManager().isBanOnLagOrDupe()) {
            long dur = plugin.getConfigManager().isPermanentOnSevere()
                    ? -1L
                    : TimeUnit.HOURS.toMillis(plugin.getConfigManager().getBanDurationHours());
            plugin.getViolationEngine().banPlayer(primaryActor, primaryName, incidentType + ": " + summary, "MinxAegis-Rollback", dur);
        }

        final UUID finalActor = primaryActor;
        final String finalName = primaryName;
        Runnable restoreTask = () -> {
            List<DatabaseManager.RollbackSnapshotData> dbSnapshots = new ArrayList<>();
            if (enabled && !toRestore.isEmpty()) {
                for (int i = toRestore.size() - 1; i >= 0; i--) {
                    BlockSnapshot s = toRestore.get(i);
                    Block b = world.getBlockAt(s.x(), s.y(), s.z());
                    try {
                        BlockData data = Bukkit.createBlockData(s.prevBlockData());
                        b.setBlockData(data, false);
                    } catch (IllegalArgumentException ex) {
                        b.setType(s.prevMaterial(), false);
                    }
                    dbSnapshots.add(new DatabaseManager.RollbackSnapshotData(
                            s.world(), s.x(), s.y(), s.z(), s.prevMaterial().name(), s.prevBlockData()
                    ));
                }
            }
            // Also clear immediate 4x4x4 contraption core blocks if not in snapshot
            for (int ox = -3; ox <= 3; ox++) {
                for (int oy = -2; oy <= 3; oy++) {
                    for (int oz = -3; oz <= 3; oz++) {
                        Block b = world.getBlockAt(center.getBlockX() + ox, center.getBlockY() + oy, center.getBlockZ() + oz);
                        if (CONTRAPTION_MATERIALS.contains(b.getType())) {
                            dbSnapshots.add(new DatabaseManager.RollbackSnapshotData(
                                    worldName, b.getX(), b.getY(), b.getZ(), b.getType().name(), "minecraft:air"
                            ));
                            b.setType(Material.AIR, false);
                        }
                    }
                }
            }

            plugin.getViolationEngine().alertStaff("<gold><bold>INSTANT ROLLBACK:</bold></gold> <yellow>" + incidentType +
                    "</yellow> <gray>restored</gray> <aqua>" + dbSnapshots.size() + " blocks</aqua> <gray>at " +
                    worldName + " " + center.getBlockX() + "," + center.getBlockY() + "," + center.getBlockZ() +
                    " (Builder: " + finalName + ")</gray>");

            if (plugin.getDiscordSecurityBot() != null && plugin.getDiscordSecurityBot().isEnabled()) {
                plugin.getDiscordSecurityBot().sendSecurityEmbed(
                        "Instant Rollback Triggered (" + incidentType + ")",
                        "**Location:** " + worldName + " (" + center.getBlockX() + ", " + center.getBlockY() + ", " + center.getBlockZ() + ")" +
                                "\n**Builder:** " + finalName +
                                "\n**Restored Blocks:** " + dbSnapshots.size() +
                                "\n**Details:** " + summary,
                        0xFFA500
                );
            }

            plugin.getDatabaseManager().logIncidentAndRollbackAsync(
                    incidentType, worldName, center.getBlockX(), center.getBlockY(), center.getBlockZ(),
                    finalActor, finalName, summary, dbSnapshots
            );
        };

        if (Bukkit.isPrimaryThread()) {
            restoreTask.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, restoreTask);
        }
    }

    public int rollbackByPlayerName(String playerName) {
        int count = 0;
        List<BlockSnapshot> matches = new ArrayList<>();
        for (Deque<BlockSnapshot> deque : chunkSnapshots.asMap().values()) {
            synchronized (deque) {
                for (BlockSnapshot snap : deque) {
                    if (snap.actorName().equalsIgnoreCase(playerName)) {
                        matches.add(snap);
                    }
                }
            }
        }
        for (int i = matches.size() - 1; i >= 0; i--) {
            BlockSnapshot s = matches.get(i);
            World w = Bukkit.getWorld(s.world());
            if (w != null) {
                Block b = w.getBlockAt(s.x(), s.y(), s.z());
                try {
                    b.setBlockData(Bukkit.createBlockData(s.prevBlockData()), false);
                } catch (IllegalArgumentException ex) {
                    b.setType(s.prevMaterial(), false);
                }
                count++;
            }
        }
        return count;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
