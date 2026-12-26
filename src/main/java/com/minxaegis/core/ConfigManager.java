package com.minxaegis.core;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;

public final class ConfigManager {
    private final MinxAegisPro plugin;
    private volatile FileConfiguration config;

    public ConfigManager(MinxAegisPro plugin) {
        this.plugin = plugin;
        plugin.saveDefaultConfig();
        this.config = plugin.getConfig();
    }

    public synchronized void reload() {
        plugin.reloadConfig();
        this.config = plugin.getConfig();
    }

    public FileConfiguration raw() {
        return config;
    }

    public boolean isLockdown() {
        return config.getBoolean("general.lockdown", false);
    }

    public synchronized void setLockdown(boolean lockdown) {
        config.set("general.lockdown", lockdown);
        plugin.saveConfig();
    }

    public String getAlertPrefix() {
        return config.getString("general.alert-prefix", "<gradient:#00f5d4:#00bbf9><bold>[Aegis]</bold></gradient> ");
    }

    public String getTamperBlockMessage() {
        return config.getString("general.tamper-block-message", "<red>Restricted command.</red>");
    }

    public String getDatabaseType() {
        return config.getString("database.type", "sqlite");
    }

    public String getSqliteFile() {
        return config.getString("database.sqlite-file", "minxaegis.db");
    }

    public String getH2File() {
        return config.getString("database.h2-file", "minxaegis_h2");
    }

    public int getPoolSize() {
        return Math.max(2, config.getInt("database.pool-size", 4));
    }

    public int getAsyncQueueCapacity() {
        return Math.max(256, config.getInt("database.async-queue-capacity", 4096));
    }

    public int getChunkScanBatch() {
        return Math.max(1, config.getInt("performance.chunk-scan-batch", 6));
    }

    public int getChunkScanIntervalTicks() {
        return Math.max(2, config.getInt("performance.chunk-scan-interval-ticks", 10));
    }

    public int getCacheMaxEntries() {
        return Math.max(500, config.getInt("performance.cache-max-entries", 5000));
    }

    public boolean isModuleEnabled(String moduleId, boolean def) {
        return config.getBoolean("modules." + moduleId, def);
    }

    public synchronized void setModuleEnabled(String moduleId, boolean enabled) {
        config.set("modules." + moduleId, enabled);
        plugin.saveConfig();
    }

    public int getViolationExpireSeconds() {
        return Math.max(10, config.getInt("anticheat.violation-expire-seconds", 45));
    }

    public int getBanDurationHours() {
        return Math.max(1, config.getInt("anticheat.ban-duration-hours", 168));
    }

    public boolean isPermanentOnSevere() {
        return config.getBoolean("anticheat.permanent-on-severe-dupe-or-lag", true);
    }

    public double getMaxSpeedBps() {
        return config.getDouble("anticheat.movement.max-speed-bps", 9.8);
    }

    public double getMaxElytraBps() {
        return config.getDouble("anticheat.movement.max-elytra-bps", 42.0);
    }

    public double getMaxStepHeight() {
        return config.getDouble("anticheat.movement.max-step-height", 0.65);
    }

    public int getMaxPacketsPerSecond() {
        return config.getInt("anticheat.movement.max-packets-per-second", 26);
    }

    public int getMovementBanVl() {
        return config.getInt("anticheat.movement.ban-vl", 14);
    }

    public double getMaxReachBlocks() {
        return config.getDouble("anticheat.combat.max-reach-blocks", 3.45);
    }

    public long getMinTotemMs() {
        return config.getLong("anticheat.combat.min-totem-ms", 85L);
    }

    public long getMinCrystalMs() {
        return config.getLong("anticheat.combat.min-crystal-ms", 55L);
    }

    public int getCombatBanVl() {
        return config.getInt("anticheat.combat.ban-vl", 12);
    }

    public int getXrayMinStone() {
        return config.getInt("anticheat.anti-xray.min-stone-before-check", 40);
    }

    public double getXrayMaxRatio() {
        return config.getDouble("anticheat.anti-xray.max-valuable-ratio", 0.14);
    }

    public int getXrayBanVl() {
        return config.getInt("anticheat.anti-xray.hidden-ore-ban-vl", 10);
    }

    public boolean isSeedCrackerProtection() {
        return config.getBoolean("anticheat.anti-xray.seedcracker-protection", true);
    }

    public int getStealthMinClicks() {
        return config.getInt("anticheat.stealth.min-clicks-for-consistency", 18);
    }

    public int getStealthMaxCps() {
        return config.getInt("anticheat.stealth.max-cps", 22);
    }

    public int getStealthBanVl() {
        return config.getInt("anticheat.stealth.ban-vl", 14);
    }

    public List<String> getBlockedBrands() {
        return config.getStringList("anticheat.client-blocker.blocked-brands");
    }

    public List<String> getBlockedChannels() {
        return config.getStringList("anticheat.client-blocker.blocked-channels");
    }

    public int getMaxRedstonePulsesPerSec() {
        return config.getInt("antilag.max-redstone-pulses-per-sec", 160);
    }

    public int getMaxPistonEventsPerSec() {
        return config.getInt("antilag.max-piston-events-per-sec", 55);
    }

    public int getMaxEntitiesPerChunk() {
        return config.getInt("antilag.max-entities-per-chunk", 55);
    }

    public int getMaxInventoryClicks500ms() {
        return config.getInt("antilag.max-inventory-clicks-500ms", 32);
    }

    public int getMaxBookPages() {
        return config.getInt("antilag.max-book-pages", 50);
    }

    public int getMaxBookChars() {
        return config.getInt("antilag.max-book-chars", 12000);
    }

    public int getRollbackRadius() {
        return Math.max(4, config.getInt("antilag.rollback-radius", 10));
    }

    public boolean isBanOnLagOrDupe() {
        return config.getBoolean("antilag.ban-on-lag-or-dupe", true);
    }

    public String getBotName() {
        return config.getString("aibot.name", "AegisBot");
    }

    public boolean isBotVisibleByDefault() {
        return config.getBoolean("aibot.visible-by-default", true);
    }

    public int getBotPatrolIntervalTicks() {
        return Math.max(2, config.getInt("aibot.patrol-interval-ticks", 6));
    }

    public int getBotInvestigateSeconds() {
        return Math.max(3, config.getInt("aibot.investigate-seconds", 10));
    }

    public String getAiHttpEndpoint() {
        return config.getString("aibot.chat-ai.http-endpoint", "");
    }

    public String getAiApiKey() {
        return config.getString("aibot.chat-ai.api-key", "");
    }

    public String getAiModel() {
        return config.getString("aibot.chat-ai.model", "gpt-4o-mini");
    }

    public int getAiTimeoutMs() {
        return Math.max(500, config.getInt("aibot.chat-ai.timeout-ms", 2800));
    }

    public boolean isDiscordEnabled() {
        return config.getBoolean("discord.enabled", false);
    }

    public String getDiscordToken() {
        return config.getString("discord.token", "");
    }

    public String getDiscordAlertChannelId() {
        return config.getString("discord.alert-channel-id", "");
    }

    public String getDiscordGuildId() {
        return config.getString("discord.guild-id", "");
    }
}
