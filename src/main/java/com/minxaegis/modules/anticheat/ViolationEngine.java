package com.minxaegis.modules.anticheat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.database.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ViolationEngine implements Listener {
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault());

    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();
    private final Cache<UUID, Map<String, AtomicInteger>> violationCache;
    private final Cache<String, Long> alertCooldowns;
    private final Set<UUID> mutedAlertStaff = ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingBans = ConcurrentHashMap.newKeySet();

    public ViolationEngine(MinxAegisPro plugin) {
        this.plugin = plugin;
        int expireSec = plugin.getConfigManager().getViolationExpireSeconds();
        int maxEntries = plugin.getConfigManager().getCacheMaxEntries();

        this.violationCache = Caffeine.newBuilder()
                .maximumSize(maxEntries)
                .expireAfterWrite(expireSec, TimeUnit.SECONDS)
                .build();

        this.alertCooldowns = Caffeine.newBuilder()
                .maximumSize(maxEntries)
                .expireAfterWrite(2, TimeUnit.SECONDS)
                .build();

        plugin.getPerfMonitor().registerCacheSizeSupplier(violationCache::estimatedSize);
    }

    public void flag(Player player, String module, String checkName, int addVl, int banThreshold, String details) {
        if (player == null || !player.isOnline() || pendingBans.contains(player.getUniqueId())) {
            return;
        }
        if (player.hasPermission("minxaegis.bypass")) {
            return;
        }

        UUID uuid = player.getUniqueId();
        Map<String, AtomicInteger> map = violationCache.get(uuid, k -> new ConcurrentHashMap<>());
        int totalVl = map.computeIfAbsent(checkName, k -> new AtomicInteger(0)).addAndGet(addVl);

        plugin.getDatabaseManager().logViolationAsync(uuid, player.getName(), module, checkName, totalVl, details);

        String alertKey = uuid + ":" + checkName;
        if (alertCooldowns.getIfPresent(alertKey) == null) {
            alertCooldowns.put(alertKey, System.currentTimeMillis());
            alertStaff("<white>" + player.getName() + "</white> <gray>flagged</gray> <aqua>" + module + "/" + checkName +
                    "</aqua> <yellow>(VL " + totalVl + "/" + banThreshold + ")</yellow> <dark_gray>[" + details + "]</dark_gray>");
        }

        if (plugin.getAegisAdminBot() != null && plugin.getAegisAdminBot().isEnabled()) {
            plugin.getAegisAdminBot().investigate(player, module + ": " + checkName);
        }

        if (totalVl >= banThreshold) {
            long durationMs = TimeUnit.HOURS.toMillis(plugin.getConfigManager().getBanDurationHours());
            banPlayer(player, module + " - " + checkName + " (" + details + ")", "MinxAegisPro-AI", durationMs);
        }
    }

    public void banPlayer(Player player, String reason, String bannedBy, long durationMillis) {
        if (player == null) {
            return;
        }
        banPlayer(player.getUniqueId(), player.getName(), reason, bannedBy, durationMillis);
    }

    public void banPlayer(UUID uuid, String playerName, String reason, String bannedBy, long durationMillis) {
        if (uuid == null || !pendingBans.add(uuid)) {
            return;
        }
        long expiresAt = durationMillis <= 0L ? -1L : System.currentTimeMillis() + durationMillis;
        plugin.getDatabaseManager().recordBanAsync(uuid, playerName, reason, bannedBy, expiresAt);

        alertStaff("<red><bold>AUTO-BAN:</bold></red> <white>" + playerName + "</white> <gray>banned for</gray> <yellow>" + reason + "</yellow>");

        if (plugin.getDiscordSecurityBot() != null && plugin.getDiscordSecurityBot().isEnabled()) {
            plugin.getDiscordSecurityBot().sendSecurityEmbed(
                    "Auto-Ban Executed",
                    "**Player:** " + playerName + "\n**Reason:** " + reason + "\n**By:** " + bannedBy +
                            "\n**Duration:** " + (expiresAt <= 0L ? "Permanent" : DATE_FMT.format(Instant.ofEpochMilli(expiresAt))),
                    0xFF3355
            );
        }

        Bukkit.getScheduler().runTask(plugin, () -> {
            Player online = Bukkit.getPlayer(uuid);
            if (online != null && online.isOnline()) {
                online.kick(buildBanComponent(reason, expiresAt));
            }
            pendingBans.remove(uuid);
        });
    }

    public Component buildBanComponent(String reason, long expiresAt) {
        String expText = expiresAt <= 0L ? "Permanent" : "Expires: " + DATE_FMT.format(Instant.ofEpochMilli(expiresAt));
        return mm.deserialize(
                "<gradient:#ff4b2b:#ff416c><bold>MINXAEGIS PRO SECURITY</bold></gradient>\n\n" +
                "<gray>You have been suspended from this server.</gray>\n" +
                "<white>Reason: <yellow>" + reason + "</yellow></white>\n" +
                "<white>" + expText + "</white>\n\n" +
                "<dark_gray>Protected by MinxAegisPro v4.1.0</dark_gray>"
        );
    }

    public void alertStaff(String miniMessageBody) {
        Component msg = mm.deserialize(plugin.getConfigManager().getAlertPrefix() + miniMessageBody);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission("minxaegis.alerts") && !mutedAlertStaff.contains(p.getUniqueId())) {
                p.sendMessage(msg);
            }
        }
        Bukkit.getConsoleSender().sendMessage(msg);
    }

    public boolean toggleAlerts(UUID staffUuid) {
        if (mutedAlertStaff.contains(staffUuid)) {
            mutedAlertStaff.remove(staffUuid);
            return true;
        } else {
            mutedAlertStaff.add(staffUuid);
            return false;
        }
    }

    public int getPlayerTotalVl(UUID uuid) {
        Map<String, AtomicInteger> map = violationCache.getIfPresent(uuid);
        if (map == null) {
            return 0;
        }
        int sum = 0;
        for (AtomicInteger ai : map.values()) {
            sum += ai.get();
        }
        return sum;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (plugin.getConfigManager().isLockdown()) {
            DatabaseManager.BanRecord ban = plugin.getDatabaseManager().getCachedBan(event.getUniqueId());
            if (ban != null) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, buildBanComponent(ban.reason(), ban.expiresAt()));
                return;
            }
            // Lockdown blocks non-whitelisted/non-op joins during emergencies
            if (!Bukkit.getOfflinePlayer(event.getUniqueId()).isOp()) {
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                        mm.deserialize("<red><bold>SERVER LOCKDOWN ACTIVE</bold></red>\n<gray>Emergency protection engaged by MinxAegisPro.</gray>"));
                return;
            }
        }

        DatabaseManager.BanRecord ban = plugin.getDatabaseManager().getCachedBan(event.getUniqueId());
        if (ban != null) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, buildBanComponent(ban.reason(), ban.expiresAt()));
        }
    }
}
