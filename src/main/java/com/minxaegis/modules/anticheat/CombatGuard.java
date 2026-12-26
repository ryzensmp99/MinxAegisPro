package com.minxaegis.modules.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class CombatGuard implements Listener, SecurityModule {
    private static final class CombatProfile {
        long lastHitMs;
        UUID lastTarget;
        float lastYaw;
        long lastTotemPopMs;
        long lastCrystalPlaceMs;
        int multiTargetHits;
    }

    private final MinxAegisPro plugin;
    private final Cache<UUID, CombatProfile> profiles;
    private volatile boolean enabled;

    public CombatGuard(MinxAegisPro plugin) {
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
        return "combat-guard";
    }

    @Override
    public String getName() {
        return "CombatGuard";
    }

    @Override
    public String getDescription() {
        return "Detects KillAura, Reach, Criticals, AutoTotem, CrystalAura, Hitbox, AntiKB.";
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

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (!enabled) {
            return;
        }
        if (!(event.getDamager() instanceof Player attacker)) {
            return;
        }
        if (attacker.hasPermission("minxaegis.bypass") || attacker.getGameMode() == GameMode.CREATIVE) {
            return;
        }

        long start = System.nanoTime();
        try {
            Entity victim = event.getEntity();
            long now = System.currentTimeMillis();
            CombatProfile cp = profiles.get(attacker.getUniqueId(), k -> new CombatProfile());

            // CrystalAura check
            if (victim instanceof EnderCrystal) {
                long delta = now - cp.lastCrystalPlaceMs;
                if (delta >= 0L && delta < plugin.getConfigManager().getMinCrystalMs()) {
                    event.setCancelled(true);
                    flag(attacker, "CrystalAura", 4, "deltaMs=" + delta);
                }
                return;
            }

            // Reach check
            Location eye = attacker.getEyeLocation();
            Location targetCenter = victim.getLocation().add(0, victim.getHeight() * 0.5, 0);
            double distance = eye.distance(targetCenter);
            double maxReach = plugin.getConfigManager().getMaxReachBlocks();
            if (distance > maxReach + 0.65) {
                event.setCancelled(true);
                flag(attacker, "Reach", 4, String.format("dist=%.2f", distance));
                return;
            }

            // Hitbox / Aim Angle check
            Vector dirToTarget = targetCenter.toVector().subtract(eye.toVector()).normalize();
            Vector lookDir = eye.getDirection().normalize();
            double dot = Math.max(-1.0, Math.min(1.0, dirToTarget.dot(lookDir)));
            double angleDeg = Math.toDegrees(Math.acos(dot));
            if (distance > 1.8 && angleDeg > 48.0) {
                event.setCancelled(true);
                flag(attacker, "Hitbox/KillAura", 4, String.format("angle=%.1f", angleDeg));
            }

            // Multi-target KillAura
            float yaw = attacker.getLocation().getYaw();
            if (cp.lastTarget != null && !cp.lastTarget.equals(victim.getUniqueId()) && (now - cp.lastHitMs) < 120L) {
                float yawDiff = Math.abs(yaw - cp.lastYaw);
                if (yawDiff > 75.0f) {
                    cp.multiTargetHits++;
                    if (cp.multiTargetHits >= 2) {
                        flag(attacker, "KillAura-Multi", 4, String.format("yawSnap=%.1f", yawDiff));
                    }
                }
            } else if ((now - cp.lastHitMs) > 600L) {
                cp.multiTargetHits = 0;
            }
            cp.lastHitMs = now;
            cp.lastTarget = victim.getUniqueId();
            cp.lastYaw = yaw;

            // Criticals check (micro-jump fake critical)
            if (!attacker.isOnGround() && attacker.getFallDistance() > 0.0f && attacker.getFallDistance() < 0.07f
                    && attacker.getVelocity().getY() >= -0.02) {
                flag(attacker, "Criticals", 2, String.format("fall=%.3f", attacker.getFallDistance()));
            }

            // Anti-Knockback check on Player victims
            if (victim instanceof Player victimPlayer && !victimPlayer.hasPermission("minxaegis.bypass")) {
                Location preLoc = victimPlayer.getLocation().clone();
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (!victimPlayer.isOnline() || victimPlayer.isDead()) {
                        return;
                    }
                    double moved = victimPlayer.getLocation().distanceSquared(preLoc);
                    if (moved < 0.002 && victimPlayer.getLocation().getBlock().getType() == Material.AIR) {
                        flag(victimPlayer, "AntiKnockback", 2, "kbMoved=0.0");
                    }
                }, 4L);
            }
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCrystalPlace(PlayerInteractEvent event) {
        if (!enabled) {
            return;
        }
        ItemStack item = event.getItem();
        if (item != null && item.getType() == Material.END_CRYSTAL) {
            CombatProfile cp = profiles.get(event.getPlayer().getUniqueId(), k -> new CombatProfile());
            cp.lastCrystalPlaceMs = System.currentTimeMillis();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTotemPop(EntityResurrectEvent event) {
        if (!enabled || !(event.getEntity() instanceof Player player)) {
            return;
        }
        if (player.hasPermission("minxaegis.bypass")) {
            return;
        }
        CombatProfile cp = profiles.get(player.getUniqueId(), k -> new CombatProfile());
        cp.lastTotemPopMs = System.currentTimeMillis();

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            ItemStack offhand = player.getInventory().getItemInOffHand();
            if (offhand.getType() == Material.TOTEM_OF_UNDYING) {
                long elapsed = System.currentTimeMillis() - cp.lastTotemPopMs;
                if (elapsed <= plugin.getConfigManager().getMinTotemMs() + 55L) {
                    flag(player, "AutoTotem", 4, "reequipMs=" + elapsed);
                }
            }
        }, 2L);
    }

    private void flag(Player player, String check, int vl, String details) {
        plugin.getViolationEngine().flag(player, getName(), check, vl, plugin.getConfigManager().getCombatBanVl(), details);
    }
}
