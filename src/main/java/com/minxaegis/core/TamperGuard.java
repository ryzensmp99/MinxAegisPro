package com.minxaegis.core;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;

import java.util.Locale;
import java.util.Set;

public final class TamperGuard implements Listener, SecurityModule {
    private static final Set<String> RESTRICTED_CMDS = Set.of(
            "pl", "plugins", "bukkit:pl", "bukkit:plugins",
            "ver", "version", "bukkit:ver", "bukkit:version",
            "about", "bukkit:about", "icanhasbukkit", "?", "bukkit:?", "help"
    );

    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();
    private volatile boolean enabled;

    public TamperGuard(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
    }

    @Override
    public String getId() {
        return "tamper-guard";
    }

    @Override
    public String getName() {
        return "TamperGuard";
    }

    @Override
    public String getDescription() {
        return "Blocks unauthorized /pl, /plugins, /aegis and plugin tampering attempts.";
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        String msg = event.getMessage().trim();
        if (msg.isEmpty() || msg.charAt(0) != '/') {
            return;
        }
        String lower = msg.substring(1).toLowerCase(Locale.ROOT);
        int space = lower.indexOf(' ');
        String root = space == -1 ? lower : lower.substring(0, space);

        if ((root.equals("aegis") || root.equals("aegispro") || root.equals("map"))
                && !player.hasPermission("minxaegis.admin")) {
            event.setCancelled(true);
            player.sendMessage(mm.deserialize(plugin.getConfigManager().getTamperBlockMessage()));
            return;
        }

        if (RESTRICTED_CMDS.contains(root) && !player.hasPermission("minxaegis.tamper.bypass")) {
            event.setCancelled(true);
            player.sendMessage(mm.deserialize(plugin.getConfigManager().getTamperBlockMessage()));
            return;
        }

        if ((lower.contains("plugman") || lower.contains("disable minxaegis") || lower.contains("unload minxaegis"))
                && !player.hasPermission("minxaegis.admin")) {
            event.setCancelled(true);
            player.sendMessage(mm.deserialize(plugin.getConfigManager().getTamperBlockMessage()));
            plugin.getViolationEngine().alertStaff("<red>Tamper attempt by <white>" + player.getName() + "</white>: " + msg + "</red>");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent event) {
        if (!enabled) {
            return;
        }
        String cmd = event.getCommand().toLowerCase(Locale.ROOT);
        if (cmd.contains("plugman disable minxaegis") || cmd.contains("plugman unload minxaegis")) {
            event.setCancelled(true);
            plugin.getLogger().warning("TamperGuard blocked external unload/disable of MinxAegisPro.");
        }
    }
}
