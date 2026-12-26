package com.minxaegis.modules.discord;

import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;

import java.awt.Color;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

public final class DiscordSecurityBot extends ListenerAdapter implements SecurityModule {
    private final MinxAegisPro plugin;
    private volatile boolean enabled;
    private volatile JDA jda;

    public DiscordSecurityBot(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isDiscordEnabled() && plugin.getConfigManager().isModuleEnabled(getId(), false);
    }

    @Override
    public String getId() {
        return "discord-bot";
    }

    @Override
    public String getName() {
        return "DiscordSecurityBot";
    }

    @Override
    public String getDescription() {
        return "JDA async security embeds & /status, /scan, /unban, /lockdown slash commands.";
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        plugin.getConfigManager().setModuleEnabled(getId(), enabled);
        if (enabled) {
            onEnable();
        } else {
            onDisable();
        }
    }

    @Override
    public void onEnable() {
        String token = plugin.getConfigManager().getDiscordToken();
        if (!enabled || token == null || token.isBlank()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                if (jda != null) {
                    jda.shutdownNow();
                }
                JDA created = JDABuilder.createLight(token)
                        .addEventListeners(this)
                        .build();
                created.awaitReady();
                this.jda = created;
                registerCommands(created);
                plugin.getLogger().info("DiscordSecurityBot connected as " + created.getSelfUser().getName());
            } catch (Exception e) {
                plugin.getLogger().warning("Failed to start DiscordSecurityBot: " + e.getMessage());
            }
        }, plugin.getDatabaseManager().getAsyncExecutor());
    }

    @Override
    public void onDisable() {
        if (jda != null) {
            JDA ref = jda;
            jda = null;
            CompletableFuture.runAsync(ref::shutdownNow);
        }
    }

    private void registerCommands(JDA client) {
        String guildId = plugin.getConfigManager().getDiscordGuildId();
        var cmdList = new net.dv8tion.jda.api.interactions.commands.build.CommandData[]{
                Commands.slash("status", "Show live MinxAegisPro TPS, cache, and AI status"),
                Commands.slash("scan", "Trigger an instant lag/dupe/security scan"),
                Commands.slash("unban", "Unban a player from MinxAegisPro")
                        .addOption(OptionType.STRING, "player", "Username or UUID", true),
                Commands.slash("lockdown", "Toggle emergency server lockdown")
                        .addOption(OptionType.BOOLEAN, "enabled", "True to enable lockdown", true)
        };
        if (guildId != null && !guildId.isBlank()) {
            Guild guild = client.getGuildById(guildId);
            if (guild != null) {
                guild.updateCommands().addCommands(cmdList).queue();
                return;
            }
        }
        client.updateCommands().addCommands(cmdList).queue();
    }

    public void sendSecurityEmbed(String title, String description, int rgb) {
        JDA client = this.jda;
        if (!enabled || client == null) {
            return;
        }
        String channelId = plugin.getConfigManager().getDiscordAlertChannelId();
        if (channelId == null || channelId.isBlank()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            TextChannel channel = client.getTextChannelById(channelId);
            if (channel != null) {
                EmbedBuilder eb = new EmbedBuilder()
                        .setTitle("MinxAegisPro | " + title)
                        .setDescription(description)
                        .setColor(new Color(rgb))
                        .setTimestamp(Instant.now())
                        .setFooter("MinxAegisPro v4.1.0");
                channel.sendMessageEmbeds(eb.build()).queue();
            }
        }, plugin.getDatabaseManager().getAsyncExecutor());
    }

    @Override
    public void onSlashCommandInteraction(@NotNull SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "status" -> {
                var pm = plugin.getPerfMonitor();
                EmbedBuilder eb = new EmbedBuilder()
                        .setTitle("MinxAegisPro Live Status")
                        .setColor(Color.CYAN)
                        .addField("TPS", String.format("%.2f", pm.getServerTps()), true)
                        .addField("MSPT", String.format("%.2f ms", pm.getMspt()), true)
                        .addField("Avg Check", String.format("%.4f ms", pm.getAvgCheckMs()), true)
                        .addField("Online Players", String.valueOf(Bukkit.getOnlinePlayers().size()), true)
                        .addField("Cache Entries", String.valueOf(pm.getActiveCacheSize()), true)
                        .addField("Lockdown", String.valueOf(plugin.getConfigManager().isLockdown()), true);
                event.replyEmbeds(eb.build()).queue();
            }
            case "scan" -> {
                Bukkit.getScheduler().runTask(plugin, () -> plugin.getLagMachineGuard().forceImmediateScan());
                event.reply("Triggered an immediate lag-machine & entity scan across loaded chunks.").queue();
            }
            case "unban" -> {
                String target = event.getOption("player").getAsString();
                plugin.getDatabaseManager().unbanAsync(target).thenAccept(ok ->
                        event.reply(ok ? "Unbanned **" + target + "** successfully." : "No active ban found for **" + target + "**.").queue());
            }
            case "lockdown" -> {
                boolean state = event.getOption("enabled").getAsBoolean();
                plugin.getConfigManager().setLockdown(state);
                event.reply("Emergency server lockdown set to **" + state + "**.").queue();
            }
            default -> {
            }
        }
    }
}
