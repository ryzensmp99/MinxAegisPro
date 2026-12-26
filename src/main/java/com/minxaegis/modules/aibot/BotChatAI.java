package com.minxaegis.modules.aibot;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class BotChatAI implements Listener, SecurityModule {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();
    private final Gson gson = new Gson();
    private final OkHttpClient httpClient;
    private volatile boolean enabled;

    public BotChatAI(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        int timeout = plugin.getConfigManager().getAiTimeoutMs();
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .build();
    }

    @Override
    public String getId() {
        return "bot-chat-ai";
    }

    @Override
    public String getName() {
        return "BotChatAI";
    }

    @Override
    public String getDescription() {
        return "Intelligent chat assistant & automated hacker-report dispatcher.";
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
    public void onAsyncChat(AsyncChatEvent event) {
        if (!enabled) {
            return;
        }
        Player sender = event.getPlayer();
        String plain = PlainTextComponentSerializer.plainText().serialize(event.message());
        String lower = plain.toLowerCase(Locale.ROOT);

        boolean mentionsBot = lower.contains("aegis") || lower.contains("bot") || lower.contains("admin");
        boolean isReport = containsReportKeyword(lower);
        boolean isGreeting = lower.equals("hi") || lower.equals("hello") || lower.startsWith("hi ") || lower.startsWith("hello ") || lower.contains("help");

        if (!mentionsBot && !isReport && !(isGreeting && lower.contains("aegis"))) {
            return;
        }

        CompletableFuture.runAsync(() -> handleQuery(sender, plain, true), plugin.getDatabaseManager().getAsyncExecutor());
    }

    public void askDirect(Player sender, String message) {
        CompletableFuture.runAsync(() -> handleQuery(sender, message, false), plugin.getDatabaseManager().getAsyncExecutor());
    }

    private void handleQuery(Player sender, String message, boolean broadcastPublic) {
        String lower = message.toLowerCase(Locale.ROOT);

        // Detect reported online player and immediately dispatch AegisBot
        if (containsReportKeyword(lower)) {
            Player reported = findMentionedPlayer(lower, sender);
            if (reported != null) {
                Bukkit.getScheduler().runTask(plugin, () -> plugin.getAegisAdminBot().investigate(reported, "Player Report"));
                sendBotReply(sender,
                        "Thank you, " + sender.getName() + "! I am flying straight to " + reported.getName() + " right now to inspect them.",
                        broadcastPublic);
                return;
            }
            sendBotReply(sender,
                    "I received your report! Please include the player's exact username so I can fly over and inspect them immediately.",
                    broadcastPublic);
            return;
        }

        String endpoint = plugin.getConfigManager().getAiHttpEndpoint();
        if (endpoint != null && !endpoint.isBlank()) {
            String aiReply = queryRemoteEndpoint(endpoint, sender.getName(), message);
            if (aiReply != null && !aiReply.isBlank()) {
                sendBotReply(sender, aiReply, broadcastPublic);
                return;
            }
        }

        sendBotReply(sender, buildLocalReply(sender.getName(), lower), broadcastPublic);
    }

    private String buildLocalReply(String senderName, String lower) {
        if (lower.contains("lag") || lower.contains("tps") || lower.contains("freeze")) {
            double tps = plugin.getPerfMonitor().getServerTps();
            return String.format("Server TPS is currently %.2f (avg check %.3f ms). LagMachineGuard is actively scanning!", tps, plugin.getPerfMonitor().getAvgCheckMs());
        }
        if (lower.contains("dupe") || lower.contains("glitch")) {
            return "DupeGuard & InstantRollbackEngine are active 24/7. Any duplication contraptions are auto-rolled back and banned within 1-2 seconds!";
        }
        if (lower.contains("status") || lower.contains("how are you")) {
            return "All MinxAegisPro shields are green! Currently " + plugin.getAegisAdminBot().getCurrentTaskLabel() + ".";
        }
        if (lower.contains("hi") || lower.contains("hello") || lower.contains("hey") || lower.contains("help")) {
            return "Hello " + senderName + "! What happened, tell me how I can help?";
        }
        return "Hello! What happened, tell me how I can help? You can report a cheater by saying their name or ask about lag/server status.";
    }

    private String queryRemoteEndpoint(String endpoint, String playerName, String prompt) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("model", plugin.getConfigManager().getAiModel());
            JsonArray messages = new JsonArray();

            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", "You are AegisBot, a helpful, concise Minecraft server AI security admin. Keep replies under 2 sentences.");
            messages.add(sys);

            JsonObject usr = new JsonObject();
            usr.addProperty("role", "user");
            usr.addProperty("content", playerName + ": " + prompt);
            messages.add(usr);

            root.add("messages", messages);

            Request.Builder req = new Request.Builder()
                    .url(endpoint)
                    .post(RequestBody.create(gson.toJson(root), JSON));
            String apiKey = plugin.getConfigManager().getAiApiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                req.addHeader("Authorization", "Bearer " + apiKey);
            }

            try (Response resp = httpClient.newCall(req.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    String body = resp.body().string();
                    JsonObject json = gson.fromJson(body, JsonObject.class);
                    if (json.has("reply")) {
                        return json.get("reply").getAsString();
                    }
                    if (json.has("choices")) {
                        return json.getAsJsonArray("choices")
                                .get(0).getAsJsonObject()
                                .getAsJsonObject("message")
                                .get("content").getAsString().trim();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void sendBotReply(Player target, String text, boolean broadcastPublic) {
        Component comp = mm.deserialize("<gradient:#00f5d4:#00bbf9><bold>[AegisBot]</bold></gradient> <white>" + text + "</white>");
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (broadcastPublic) {
                Bukkit.broadcast(comp);
            } else if (target.isOnline()) {
                target.sendMessage(comp);
            }
        });
    }

    private Player findMentionedPlayer(String lowerMsg, Player reporter) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getUniqueId().equals(reporter.getUniqueId()) && lowerMsg.contains(p.getName().toLowerCase(Locale.ROOT))) {
                return p;
            }
        }
        return null;
    }

    private boolean containsReportKeyword(String lower) {
        return lower.contains("hack") || lower.contains("cheat") || lower.contains("xray")
                || lower.contains("killaura") || lower.contains("flying") || lower.contains("fly")
                || lower.contains("speed") || lower.contains("report") || lower.contains("grief");
    }
}
