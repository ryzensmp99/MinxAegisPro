package com.minxaegis.gui;

import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.PerfMonitor;
import com.minxaegis.core.SecurityModule;
import com.minxaegis.database.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AegisMasterGUI implements Listener {
    public enum Page { MAIN, BANS, ROLLBACKS }

    private static final class AegisHolder implements InventoryHolder {
        private final Page page;
        private final Map<Integer, String> slotActions = new HashMap<>();
        private Inventory inventory;

        AegisHolder(Page page) {
            this.page = page;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }
    }

    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();

    public AegisMasterGUI(MinxAegisPro plugin) {
        this.plugin = plugin;
    }

    public void openMain(Player player) {
        AegisHolder holder = new AegisHolder(Page.MAIN);
        Inventory inv = Bukkit.createInventory(holder, 54, mm.deserialize("<gradient:#00f5d4:#00bbf9><bold>MinxAegisPro Control Center</bold></gradient>"));
        holder.inventory = inv;

        ItemStack filler = makeItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, filler);
        }

        PerfMonitor pm = plugin.getPerfMonitor();
        inv.setItem(4, makeItem(Material.NETHER_STAR, "<aqua><bold>Live System Telemetry</bold></aqua>", List.of(
                "<gray>TPS: <green>" + String.format("%.2f", pm.getServerTps()) + "</green> | MSPT: <yellow>" + String.format("%.2f ms", pm.getMspt()) + "</yellow>",
                "<gray>Avg Check: <aqua>" + String.format("%.4f ms", pm.getAvgCheckMs()) + "</aqua>",
                "<gray>Active Cache: <white>" + pm.getActiveCacheSize() + "</white> | Async Queue: <white>" + pm.getAsyncQueueSize() + "</white>",
                "<gray>AegisBot: <green>" + plugin.getAegisAdminBot().getCurrentTaskLabel() + "</green>"
        )));

        // Module toggle switches (slots 19..34)
        int[] moduleSlots = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32};
        int idx = 0;
        for (SecurityModule mod : plugin.getModules()) {
            if (idx >= moduleSlots.length) {
                break;
            }
            int slot = moduleSlots[idx++];
            boolean on = mod.isEnabled();
            inv.setItem(slot, makeItem(
                    on ? Material.LIME_DYE : Material.GRAY_DYE,
                    (on ? "<green><bold>" : "<red><bold>") + mod.getName() + "</bold>" + (on ? " [ON]</green>" : " [OFF]</red>"),
                    List.of("<gray>" + mod.getDescription(), "<yellow>Click to toggle module</yellow>")
            ));
            holder.slotActions.put(slot, "toggle:" + mod.getId());
        }

        // Utility controls on bottom row
        boolean botVis = plugin.getAegisAdminBot().isVisible();
        inv.setItem(46, makeItem(botVis ? Material.BEACON : Material.GLASS,
                "<aqua><bold>AegisBot Visibility:</bold> " + (botVis ? "<green>VISIBLE" : "<yellow>STEALTH") + "</aqua>",
                List.of("<gray>Click to toggle 24/7 patrol entity visibility")));
        holder.slotActions.put(46, "botvis");

        inv.setItem(48, makeItem(Material.IRON_BARS, "<red><bold>Flagged & Banned Players</bold></red>",
                List.of("<gray>View active bans & click to unban")));
        holder.slotActions.put(48, "open:bans");

        inv.setItem(49, makeItem(Material.SPYGLASS, "<gold><bold>Instant Security Scan</bold></gold>",
                List.of("<gray>Force an immediate lag/dupe entity scan")));
        holder.slotActions.put(49, "scan");

        inv.setItem(50, makeItem(Material.CLOCK, "<yellow><bold>Instant Rollback Logs</bold></yellow>",
                List.of("<gray>View recent lag/dupe incidents & restored blocks")));
        holder.slotActions.put(50, "open:rollbacks");

        boolean lockdown = plugin.getConfigManager().isLockdown();
        inv.setItem(52, makeItem(lockdown ? Material.REDSTONE_BLOCK : Material.EMERALD_BLOCK,
                lockdown ? "<red><bold>LOCKDOWN: ENGAGED</bold></red>" : "<green><bold>LOCKDOWN: OFF</bold></green>",
                List.of("<gray>Click to toggle emergency server lockdown")));
        holder.slotActions.put(52, "lockdown");

        player.openInventory(inv);
    }

    public void openBans(Player player) {
        plugin.getDatabaseManager().getActiveBansAsync(36).thenAccept(bans -> Bukkit.getScheduler().runTask(plugin, () -> {
            AegisHolder holder = new AegisHolder(Page.BANS);
            Inventory inv = Bukkit.createInventory(holder, 54, mm.deserialize("<red><bold>Active MinxAegis Bans</bold></red>"));
            holder.inventory = inv;

            int slot = 0;
            for (DatabaseManager.BanRecord ban : bans) {
                if (slot >= 45) {
                    break;
                }
                inv.setItem(slot, makeItem(Material.PLAYER_HEAD, "<red>" + ban.playerName() + "</red>", List.of(
                        "<gray>Reason: <white>" + ban.reason(),
                        "<gray>By: <white>" + ban.bannedBy(),
                        "<yellow>Click to UNBAN</yellow>"
                )));
                holder.slotActions.put(slot, "unban:" + ban.uuid());
                slot++;
            }

            inv.setItem(49, makeItem(Material.ARROW, "<white>Back to Control Center</white>", List.of()));
            holder.slotActions.put(49, "open:main");
            player.openInventory(inv);
        }));
    }

    public void openRollbacks(Player player) {
        plugin.getDatabaseManager().getRecentIncidentsAsync(36).thenAccept(incidents -> Bukkit.getScheduler().runTask(plugin, () -> {
            AegisHolder holder = new AegisHolder(Page.ROLLBACKS);
            Inventory inv = Bukkit.createInventory(holder, 54, mm.deserialize("<gold><bold>Rollback & Incident Logs</bold></gold>"));
            holder.inventory = inv;

            int slot = 0;
            for (DatabaseManager.IncidentRecord inc : incidents) {
                if (slot >= 45) {
                    break;
                }
                inv.setItem(slot, makeItem(Material.PAPER, "<gold>#" + inc.id() + " " + inc.type() + "</gold>", List.of(
                        "<gray>Actor: <white>" + (inc.actorName() != null ? inc.actorName() : "Unknown"),
                        "<gray>Location: <white>" + inc.world() + " " + inc.x() + "," + inc.y() + "," + inc.z(),
                        "<gray>Restored Blocks: <aqua>" + inc.rolledBackBlocks(),
                        "<gray>Summary: <white>" + inc.summary()
                )));
                slot++;
            }

            inv.setItem(49, makeItem(Material.ARROW, "<white>Back to Control Center</white>", List.of()));
            holder.slotActions.put(49, "open:main");
            player.openInventory(inv);
        }));
    }

    @EventHandler
    public void onGuiClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof AegisHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        String action = holder.slotActions.get(event.getRawSlot());
        if (action == null) {
            return;
        }

        if (action.startsWith("toggle:")) {
            String modId = action.substring("toggle:".length());
            SecurityModule mod = plugin.getModule(modId);
            if (mod != null) {
                mod.setEnabled(!mod.isEnabled());
                openMain(player);
            }
        } else if (action.equals("botvis")) {
            plugin.getAegisAdminBot().setVisible(!plugin.getAegisAdminBot().isVisible());
            openMain(player);
        } else if (action.equals("scan")) {
            plugin.getLagMachineGuard().forceImmediateScan();
            player.sendMessage(mm.deserialize(plugin.getConfigManager().getAlertPrefix() + "<green>Instant security scan completed!</green>"));
            openMain(player);
        } else if (action.equals("lockdown")) {
            boolean next = !plugin.getConfigManager().isLockdown();
            plugin.getConfigManager().setLockdown(next);
            openMain(player);
        } else if (action.equals("open:bans")) {
            openBans(player);
        } else if (action.equals("open:rollbacks")) {
            openRollbacks(player);
        } else if (action.equals("open:main")) {
            openMain(player);
        } else if (action.startsWith("unban:")) {
            String uuid = action.substring("unban:".length());
            plugin.getDatabaseManager().unbanAsync(uuid).thenAccept(ok -> Bukkit.getScheduler().runTask(plugin, () -> {
                player.sendMessage(mm.deserialize(plugin.getConfigManager().getAlertPrefix() + (ok ? "<green>Player unbanned.</green>" : "<red>Unban failed.</red>")));
                openBans(player);
            }));
        }
    }

    private ItemStack makeItem(Material mat, String name, List<String> loreLines) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(mm.deserialize(name));
            if (!loreLines.isEmpty()) {
                List<Component> lore = new ArrayList<>(loreLines.size());
                for (String l : loreLines) {
                    lore.add(mm.deserialize(l));
                }
                meta.lore(lore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
