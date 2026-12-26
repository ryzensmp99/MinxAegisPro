package com.minxaegis.modules.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class StealthHeuristicEngine implements Listener, SecurityModule {
    private static final class StealthProfile {
        long lastSwingMs;
        long[] clickIntervals = new long[20];
        int clickIdx;
        int clickCount;
        int cpsWindowCount;
        long cpsWindowStart;

        float lastYaw;
        float lastPitch;
        float lastDeltaYaw;
        int zeroGcdCount;

        long lastBreakMs;
        int fastBreakStreak;
    }

    private final MinxAegisPro plugin;
    private final Cache<UUID, StealthProfile> profiles;
    private volatile boolean enabled;

    public StealthHeuristicEngine(MinxAegisPro plugin) {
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
        return "stealth-heuristics";
    }

    @Override
    public String getName() {
        return "StealthHeuristicEngine";
    }

    @Override
    public String getDescription() {
        return "Detects ghost clients via rotation GCD snaps, click consistency & fast-break.";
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
    public void onArmSwing(PlayerAnimationEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass") || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }

        long start = System.nanoTime();
        try {
            long now = System.currentTimeMillis();
            StealthProfile sp = profiles.get(player.getUniqueId(), k -> new StealthProfile());

            if (now - sp.cpsWindowStart >= 1000L) {
                sp.cpsWindowStart = now;
                sp.cpsWindowCount = 1;
            } else {
                sp.cpsWindowCount++;
                if (sp.cpsWindowCount > plugin.getConfigManager().getStealthMaxCps()) {
                    plugin.getViolationEngine().flag(player, getName(), "AutoClicker-CPS", 3,
                            plugin.getConfigManager().getStealthBanVl(), "cps=" + sp.cpsWindowCount);
                }
            }

            if (sp.lastSwingMs > 0L) {
                long dt = now - sp.lastSwingMs;
                if (dt > 10L && dt < 350L) {
                    sp.clickIntervals[sp.clickIdx % sp.clickIntervals.length] = dt;
                    sp.clickIdx++;
                    sp.clickCount = Math.min(sp.clickIntervals.length, sp.clickCount + 1);

                    int minReq = Math.min(sp.clickIntervals.length, plugin.getConfigManager().getStealthMinClicks());
                    if (sp.clickCount >= minReq) {
                        double mean = 0.0;
                        for (int i = 0; i < sp.clickCount; i++) {
                            mean += sp.clickIntervals[i];
                        }
                        mean /= sp.clickCount;
                        double variance = 0.0;
                        for (int i = 0; i < sp.clickCount; i++) {
                            double d = sp.clickIntervals[i] - mean;
                            variance += d * d;
                        }
                        variance /= sp.clickCount;
                        if (mean < 95.0 && variance < 4.5) {
                            plugin.getViolationEngine().flag(player, getName(), "Click-Consistency", 3,
                                    plugin.getConfigManager().getStealthBanVl(),
                                    String.format("mean=%.1fms,var=%.2f", mean, variance));
                            sp.clickCount = 0;
                        }
                    }
                }
            }
            sp.lastSwingMs = now;
        } finally {
            plugin.getPerfMonitor().recordCheck(start);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRotation(PlayerMoveEvent event) {
        if (!enabled || event.getTo() == null) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass")) {
            return;
        }

        float yaw = event.getTo().getYaw();
        float pitch = event.getTo().getPitch();
        StealthProfile sp = profiles.get(player.getUniqueId(), k -> new StealthProfile());

        float dyaw = Math.abs(yaw - sp.lastYaw);
        float dpitch = Math.abs(pitch - sp.lastPitch);
        if (dyaw > 0.01f && dpitch == 0.0f && dyaw > 25.0f && sp.lastDeltaYaw > 25.0f) {
            sp.zeroGcdCount++;
            if (sp.zeroGcdCount >= 5) {
                plugin.getViolationEngine().flag(player, getName(), "AimAssist-Snap", 3,
                        plugin.getConfigManager().getStealthBanVl(), String.format("dyaw=%.1f", dyaw));
                sp.zeroGcdCount = 0;
            }
        } else if (dpitch > 0.05f) {
            sp.zeroGcdCount = 0;
        }

        sp.lastYaw = yaw;
        sp.lastPitch = pitch;
        sp.lastDeltaYaw = dyaw;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreakSpeed(BlockBreakEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        if (player.hasPermission("minxaegis.bypass") || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        Material type = event.getBlock().getType();
        float hardness = type.getHardness();
        if (hardness < 1.5f) {
            return;
        }
        PotionEffect haste = player.getPotionEffect(PotionEffectType.HASTE);
        if (haste != null && haste.getAmplifier() >= 1) {
            return;
        }

        ItemStack hand = player.getInventory().getItemInMainHand();
        long now = System.currentTimeMillis();
        StealthProfile sp = profiles.get(player.getUniqueId(), k -> new StealthProfile());
        long dt = now - sp.lastBreakMs;
        sp.lastBreakMs = now;

        // Obsidian/deepslate/ancient debris abnormal break rate without instamine
        if (dt > 0L && dt < 120L && hardness >= 3.0f && hand.getType() != Material.NETHERITE_PICKAXE) {
            sp.fastBreakStreak++;
            if (sp.fastBreakStreak >= 3) {
                event.setCancelled(true);
                plugin.getViolationEngine().flag(player, getName(), "FastBreak", 4,
                        plugin.getConfigManager().getStealthBanVl(), "block=" + type.name() + ",dt=" + dt + "ms");
                sp.fastBreakStreak = 0;
            }
        } else {
            sp.fastBreakStreak = 0;
        }
    }
}
