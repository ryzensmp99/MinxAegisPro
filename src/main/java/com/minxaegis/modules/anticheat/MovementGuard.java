package com.minxaegis.modules.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class MovementGuard implements Listener, SecurityModule {
    private static final class MoveProfile {
        long secondWindowStart;
        int packetCount;
        int airTicks;
        int waterWalkStreak;
        int boatAirTicks;
        long lastTeleportMs;
        long lastDamageMs;
        long lastMoveMs;
    }

    private final MinxAegisPro plugin;
    private final Cache<UUID, MoveProfile> profiles;
    private volatile boolean enabled;

    public MovementGuard(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.profiles = Caffeine.newBuilder()
                .maximumSize(plugin.getConfigManager().getCacheMaxEntries())
                .expireAfterAccess(5, TimeUnit.MINUTES)
                .build();
        plugin.getPerfMonitor().registerCacheSizeSupplier(profiles::estimatedSize);
    }

    @Override
    public String getId() {
        return "movement-guard";
    }

    @Override
    public String getName() {
        return "MovementGuard";
    }

    @Override
    public String getDescription() {
        return "Detects BoatFly, ElytraFly, Speed, Jesus, Phase, Scaffold, Blink, Step, Timer.";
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
    public void onTeleport(PlayerTeleportEvent event) {
        MoveProfile p = profiles.getIfPresent(event.getPlayer().getUniqueId());
        if (p != null) {
            p.lastTeleportMs = System.currentTimeMillis();
            p.airTicks = 0;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            MoveProfile p = profiles.get(player.getUniqueId(), k -> new MoveProfile());
            p.lastDamageMs = System.currentTimeMillis();
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass")) {
            return;
        }
        GameMode gm = player.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR || player.getAllowFlight() || player.isFlying()) {
            return;
        }

        Location to = event.getTo();
        Location from = event.getFrom();
        if (to == null || from.getWorld() != to.getWorld()) {
            return;
        }

        long start = System.nanoTime();
        try {
            long now = System.currentTimeMillis();
            MoveProfile profile = profiles.get(player.getUniqueId(), k -> new MoveProfile());
            if (now - profile.lastTeleportMs < 1500L) {
                profile.lastMoveMs = now;
                return;
            }

            // Timer check
            if (now - profile.secondWindowStart >= 1000L) {
                profile.secondWindowStart = now;
                profile.packetCount = 1;
            } else {
                profile.packetCount++;
                int maxPps = plugin.getConfigManager().getMaxPacketsPerSecond();
                if (profile.packetCount > maxPps && (now - profile.lastMoveMs) < 120L) {
                    flag(player, "Timer", 2, "pps=" + profile.packetCount);
                }
            }

            double dx = to.getX() - from.getX();
            double dz = to.getZ() - from.getZ();
            double dy = to.getY() - from.getY();
            double horizDist = Math.hypot(dx, dz);

            // Blink check: sudden large warp after packet stall without teleport
            if (profile.lastMoveMs > 0L && (now - profile.lastMoveMs) > 650L && horizDist > 7.5 && !player.isGliding()) {
                event.setCancelled(true);
                flag(player, "Blink", 4, String.format("gap=%dms,dist=%.2f", now - profile.lastMoveMs, horizDist));
            }
            profile.lastMoveMs = now;

            // Boat Fly
            Entity vehicle = player.getVehicle();
            if (vehicle instanceof Boat) {
                Material under = to.clone().subtract(0, 0.35, 0).getBlock().getType();
                if (under == Material.AIR && dy >= -0.02) {
                    profile.boatAirTicks++;
                    if (profile.boatAirTicks > 12) {
                        event.setCancelled(true);
                        flag(player, "BoatFly", 3, "airTicks=" + profile.boatAirTicks);
                    }
                } else {
                    profile.boatAirTicks = 0;
                }
                return;
            }
            profile.boatAirTicks = 0;

            // Elytra Fly
            if (player.isGliding()) {
                double maxElytraPerTick = plugin.getConfigManager().getMaxElytraBps() / 20.0;
                if (horizDist > maxElytraPerTick * 1.45) {
                    event.setCancelled(true);
                    flag(player, "ElytraFly", 3, String.format("bps=%.1f", horizDist * 20.0));
                }
                return;
            }

            // Phase / NoClip check
            Block headBlock = to.clone().add(0, 1.62, 0).getBlock();
            Block feetBlock = to.getBlock();
            if (headBlock.getType().isOccluding() && feetBlock.getType().isOccluding() && horizDist > 0.28) {
                event.setCancelled(true);
                flag(player, "Phase/NoClip", 4, "block=" + feetBlock.getType().name());
                return;
            }

            // Step check (ignore knockback & slime/stairs/slabs)
            boolean recentKb = (now - profile.lastDamageMs) < 1200L;
            if (!recentKb && dy > plugin.getConfigManager().getMaxStepHeight() && dy < 1.25 && horizDist > 0.08) {
                Material below = from.clone().subtract(0, 0.1, 0).getBlock().getType();
                Material atTo = to.getBlock().getType();
                if (below.isSolid() && !atTo.name().contains("SLAB") && !atTo.name().contains("STAIR") && below != Material.SLIME_BLOCK) {
                    flag(player, "Step", 3, String.format("dy=%.2f", dy));
                }
            }

            // WaterWalk (Jesus)
            Block belowFeet = to.clone().subtract(0, 0.15, 0).getBlock();
            if (belowFeet.getType() == Material.WATER && feetBlock.getType() == Material.AIR && Math.abs(dy) < 0.02 && horizDist > 0.21) {
                profile.waterWalkStreak++;
                if (profile.waterWalkStreak > 10) {
                    flag(player, "WaterWalk", 3, "streak=" + profile.waterWalkStreak);
                }
            } else {
                profile.waterWalkStreak = 0;
            }

            // Speed check
            if (!recentKb && horizDist > 0.0) {
                double speedMult = 1.0;
                PotionEffect speedEff = player.getPotionEffect(PotionEffectType.SPEED);
                if (speedEff != null) {
                    speedMult += 0.22 * (speedEff.getAmplifier() + 1);
                }
                if (belowFeet.getType().name().contains("ICE")) {
                    speedMult += 0.8;
                }
                double maxTickDist = (plugin.getConfigManager().getMaxSpeedBps() / 20.0) * speedMult;
                if (horizDist > maxTickDist * 1.25) {
                    flag(player, "Speed", 3, String.format("bps=%.2f", horizDist * 20.0));
                }
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onScaffoldPlace(BlockPlaceEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass") || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        long start = System.nanoTime();
        try {
            Location pLoc = player.getLocation();
            Block placed = event.getBlockPlaced();
            // Scaffold: placing directly under feet while looking forward/up or high pitch speed
            if (placed.getY() == pLoc.getBlockY() - 1
                    && Math.abs(placed.getX() - pLoc.getBlockX()) <= 1
                    && Math.abs(placed.getZ() - pLoc.getBlockZ()) <= 1
                    && pLoc.getPitch() < 42.0f
                    && player.isSprinting()) {
                event.setCancelled(true);
                flag(player, "Scaffold", 4, String.format("pitch=%.1f", pLoc.getPitch()));
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    private void flag(Player player, String check, int vl, String details) {
        plugin.getViolationEngine().flag(player, getName(), check, vl, plugin.getConfigManager().getMovementBanVl(), details);
    }
}
