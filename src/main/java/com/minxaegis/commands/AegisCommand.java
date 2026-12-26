package com.minxaegis.commands;

import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.PerfMonitor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class AegisCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
            "gui", "bot", "chat", "scan", "perf", "alerts", "bans", "rollback", "lockdown", "reload"
    );

    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();

    public AegisCommand(MinxAegisPro plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("minxaegis.admin")) {
            sender.sendMessage(mm.deserialize(plugin.getConfigManager().getTamperBlockMessage()));
            return true;
        }
        if (args.length == 0) {
            if (sender instanceof Player player) {
                plugin.getMasterGUI().openMain(player);
            } else {
                sendHelp(sender);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        String prefix = plugin.getConfigManager().getAlertPrefix();

        switch (sub) {
            case "gui" -> {
                if (sender instanceof Player player) {
                    plugin.getMasterGUI().openMain(player);
                } else {
                    sender.sendMessage(mm.deserialize(prefix + "<red>GUI can only be opened in-game.</red>"));
                }
            }
            case "bot" -> {
                boolean next = !plugin.getAegisAdminBot().isVisible();
                plugin.getAegisAdminBot().setVisible(next);
                sender.sendMessage(mm.deserialize(prefix + "<aqua>AegisBot visibility set to: " + (next ? "<green>VISIBLE</green>" : "<yellow>STEALTH</yellow>")));
            }
            case "chat" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(mm.deserialize(prefix + "<red>Chat command requires a player.</red>"));
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage(mm.deserialize(prefix + "<yellow>Usage: /aegis chat <message></yellow>"));
                    return true;
                }
                String text = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
                plugin.getBotChatAI().askDirect(player, text);
            }
            case "scan" -> {
                plugin.getLagMachineGuard().forceImmediateScan();
                sender.sendMessage(mm.deserialize(prefix + "<green>Instant lag/dupe chunk scan completed.</green>"));
            }
            case "perf" -> {
                PerfMonitor pm = plugin.getPerfMonitor();
                sender.sendMessage(mm.deserialize(prefix + "<aqua><bold>Performance Monitor</bold></aqua>"));
                sender.sendMessage(mm.deserialize("<gray>• Avg Check Time: <green>" + String.format("%.4f ms", pm.getAvgCheckMs()) +
                        "</green> (Peak: <yellow>" + String.format("%.4f ms", pm.getMaxCheckMs()) + "</yellow>)"));
                sender.sendMessage(mm.deserialize("<gray>• Total Checks Executed: <white>" + pm.getTotalChecks() + "</white>"));
                sender.sendMessage(mm.deserialize("<gray>• Active Caffeine Cache Size: <white>" + pm.getActiveCacheSize() + "</white>"));
                sender.sendMessage(mm.deserialize("<gray>• Async DB Queue Size: <white>" + pm.getAsyncQueueSize() + "</white>"));
                sender.sendMessage(mm.deserialize("<gray>• Server TPS: <green>" + String.format("%.2f", pm.getServerTps()) +
                        "</green> | MSPT: <yellow>" + String.format("%.2f ms", pm.getMspt()) + "</yellow>"));
            }
            case "alerts" -> {
                if (sender instanceof Player player) {
                    boolean on = plugin.getViolationEngine().toggleAlerts(player.getUniqueId());
                    sender.sendMessage(mm.deserialize(prefix + "<white>Staff alerts: " + (on ? "<green>ENABLED</green>" : "<red>MUTED</red>")));
                }
            }
            case "bans" -> {
                if (args.length >= 3 && args[1].equalsIgnoreCase("unban")) {
                    plugin.getDatabaseManager().unbanAsync(args[2]).thenAccept(ok -> Bukkit.getScheduler().runTask(plugin, () ->
                            sender.sendMessage(mm.deserialize(prefix + (ok ? "<green>Unbanned " + args[2] + ".</green>" : "<red>No active ban for " + args[2] + ".</red>")))));
                } else if (sender instanceof Player player) {
                    plugin.getMasterGUI().openBans(player);
                } else {
                    plugin.getDatabaseManager().getActiveBansAsync(15).thenAccept(list -> Bukkit.getScheduler().runTask(plugin, () -> {
                        sender.sendMessage(mm.deserialize(prefix + "<red>Active Bans (" + list.size() + "):</red>"));
                        for (var b : list) {
                            sender.sendMessage(mm.deserialize("<gray>- <white>" + b.playerName() + "</white>: <yellow>" + b.reason() + "</yellow>"));
                        }
                    }));
                }
            }
            case "rollback" -> {
                if (args.length >= 2) {
                    int restored = plugin.getInstantRollbackEngine().rollbackByPlayerName(args[1]);
                    sender.sendMessage(mm.deserialize(prefix + "<gold>Rolled back <aqua>" + restored + "</aqua> blocks placed by <white>" + args[1] + "</white>.</gold>"));
                } else if (sender instanceof Player player) {
                    plugin.getMasterGUI().openRollbacks(player);
                } else {
                    sender.sendMessage(mm.deserialize(prefix + "<yellow>Usage: /aegis rollback <player></yellow>"));
                }
            }
            case "lockdown" -> {
                boolean next = args.length >= 2
                        ? args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("true")
                        : !plugin.getConfigManager().isLockdown();
                plugin.getConfigManager().setLockdown(next);
                sender.sendMessage(mm.deserialize(prefix + (next ? "<red><bold>LOCKDOWN ENGAGED!</bold></red>" : "<green>Lockdown disabled.</green>")));
            }
            case "reload" -> {
                plugin.getConfigManager().reload();
                sender.sendMessage(mm.deserialize(prefix + "<green>Configuration reloaded cleanly.</green>"));
            }
            default -> sendHelp(sender);
        }
        return true;
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(mm.deserialize(plugin.getConfigManager().getAlertPrefix() + "<aqua>Commands:</aqua> <gray>/aegis <" + String.join("|", SUBCOMMANDS) + "></gray>"));
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (!sender.hasPermission("minxaegis.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String s : SUBCOMMANDS) {
                if (s.startsWith(p)) {
                    out.add(s);
                }
            }
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("bans")) {
            return List.of("unban");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("lockdown")) {
            return List.of("on", "off");
        }
        return null;
    }
}
