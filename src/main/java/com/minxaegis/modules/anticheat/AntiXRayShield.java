package com.minxaegis.modules.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class AntiXRayShield implements Listener, SecurityModule {
    private static final Set<Material> VALUABLE_ORES = Set.of(
            Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE,
            Material.ANCIENT_DEBRIS, Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE
    );

    private static final BlockFace[] FACES = {
            BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    private static final class MiningProfile {
        int baseBlocks;
        int valuableOres;
        int hiddenOres;
        int tunnelTurns;
        Location lastOreLoc;
    }

    private final MinxAegisPro plugin;
    private final Cache<UUID, MiningProfile> profiles;
    private volatile boolean enabled;

    public AntiXRayShield(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.profiles = Caffeine.newBuilder()
                .maximumSize(plugin.getConfigManager().getCacheMaxEntries())
                .expireAfterWrite(30, TimeUnit.MINUTES)
                .build();
        plugin.getPerfMonitor().registerCacheSizeSupplier(profiles::estimatedSize);
    }

    @Override
    public String getId() {
        return "anti-xray";
    }

    @Override
    public String getName() {
        return "AntiXRayShield";
    }

    @Override
    public String getDescription() {
        return "Multi-layer X-Ray heuristic, hidden-ore check, tunnel tracker & SeedCracker shield.";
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
    public void onBlockBreak(BlockBreakEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass") || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }

        Block block = event.getBlock();
        Material type = block.getType();
        boolean isOre = VALUABLE_ORES.contains(type);
        boolean isStone = type == Material.STONE || type == Material.DEEPSLATE || type == Material.NETHERRACK || type == Material.TUFF;
        if (!isOre && !isStone) {
            return;
        }

        long start = System.nanoTime();
        try {
            MiningProfile mp = profiles.get(player.getUniqueId(), k -> new MiningProfile());
            if (isStone) {
                mp.baseBlocks++;
                return;
            }

            mp.valuableOres++;
            int banVl = plugin.getConfigManager().getXrayBanVl();

            // Hidden-ore exposure check (all 6 neighbors occluding -> zero cave/air exposure)
            if (block.getY() < 45 && isCompletelyHidden(block)) {
                mp.hiddenOres++;
                if (mp.hiddenOres >= 4) {
                    plugin.getViolationEngine().flag(player, getName(), "HiddenOre-XRay", 3, banVl,
                            "ore=" + type.name() + ",hidden=" + mp.hiddenOres);
                }
            }

            // Straight-to-ore tunnel tracking
            Location loc = block.getLocation();
            if (mp.lastOreLoc != null && mp.lastOreLoc.getWorld() == loc.getWorld()) {
                double dist = mp.lastOreLoc.distance(loc);
                if (dist > 10.0 && dist < 48.0 && loc.getY() < 35) {
                    mp.tunnelTurns++;
                    if (mp.tunnelTurns >= 4) {
                        plugin.getViolationEngine().flag(player, getName(), "Tunnel-XRay", 3, banVl,
                                "oreChain=" + mp.tunnelTurns);
                    }
                }
            }
            mp.lastOreLoc = loc;

            // Mining ratio heuristic
            int minStone = plugin.getConfigManager().getXrayMinStone();
            if (mp.baseBlocks >= minStone) {
                double ratio = (double) mp.valuableOres / mp.baseBlocks;
                if (ratio > plugin.getConfigManager().getXrayMaxRatio()) {
                    plugin.getViolationEngine().flag(player, getName(), "Ratio-XRay", 3, banVl,
                            String.format("ratio=%.2f (%d/%d)", ratio, mp.valuableOres, mp.baseBlocks));
                }
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSeedCommand(PlayerCommandPreprocessEvent event) {
        if (!enabled || !plugin.getConfigManager().isSeedCrackerProtection()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.admin")) {
            return;
        }
        String lower = event.getMessage().toLowerCase(Locale.ROOT);
        if (lower.startsWith("/seed") || lower.contains("seedcracker")) {
            event.setCancelled(true);
            plugin.getViolationEngine().flag(player, getName(), "SeedCracker-Probe", 5, plugin.getConfigManager().getXrayBanVl(), "cmd=" + lower);
        }
    }

    private boolean isCompletelyHidden(Block block) {
        for (BlockFace face : FACES) {
            Material adj = block.getRelative(face).getType();
            if (!adj.isOccluding()) {
                return false;
            }
        }
        return true;
    }
}
