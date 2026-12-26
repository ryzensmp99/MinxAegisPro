package com.minxaegis.modules.anticheat;

import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public final class ClientBlocker implements Listener, PluginMessageListener, SecurityModule {
    private static final String BRAND_CHANNEL = "minecraft:brand";

    private final MinxAegisPro plugin;
    private volatile boolean enabled;

    public ClientBlocker(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
    }

    @Override
    public String getId() {
        return "client-blocker";
    }

    @Override
    public String getName() {
        return "ClientBlocker";
    }

    @Override
    public String getDescription() {
        return "Blocks hacked client brand signatures and unauthorized plugin channels.";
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

    @Override
    public void onEnable() {
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, BRAND_CHANNEL, this);
        for (String ch : plugin.getConfigManager().getBlockedChannels()) {
            if (ch.contains(":")) {
                try {
                    Bukkit.getMessenger().registerIncomingPluginChannel(plugin, ch, this);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
    }

    @Override
    public void onDisable() {
        Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, this);
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!enabled || player.hasPermission("minxaegis.bypass")) {
            return;
        }

        if (message.length > 512) {
            plugin.getViolationEngine().flag(player, getName(), "PayloadOverflow", 15, 10,
                    "channel=" + channel + ",bytes=" + message.length);
            return;
        }

        List<String> blockedChannels = plugin.getConfigManager().getBlockedChannels();
        if (blockedChannels.contains(channel)) {
            plugin.getViolationEngine().flag(player, getName(), "BlockedChannel", 12, 10, "channel=" + channel);
            return;
        }

        if (BRAND_CHANNEL.equals(channel)) {
            String brand = new String(message, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            for (String bad : plugin.getConfigManager().getBlockedBrands()) {
                if (brand.contains(bad.toLowerCase(Locale.ROOT))) {
                    plugin.getViolationEngine().flag(player, getName(), "BlacklistedClient", 15, 10, "brand=" + brand);
                    return;
                }
            }
        }
    }
}
