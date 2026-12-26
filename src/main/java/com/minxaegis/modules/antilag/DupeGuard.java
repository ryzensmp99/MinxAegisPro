package com.minxaegis.modules.antilag;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.ChestedHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.inventory.meta.BookMeta;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class DupeGuard implements Listener, SecurityModule {
    private static final Set<Material> DUPE_SENSITIVE_BLOCKS = Set.of(
            Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL,
            Material.TNT, Material.BIG_DRIPLEAF, Material.BIG_DRIPLEAF_STEM,
            Material.WHITE_CARPET, Material.ORANGE_CARPET, Material.MAGENTA_CARPET, Material.LIGHT_BLUE_CARPET,
            Material.YELLOW_CARPET, Material.LIME_CARPET, Material.PINK_CARPET, Material.GRAY_CARPET,
            Material.LIGHT_GRAY_CARPET, Material.CYAN_CARPET, Material.PURPLE_CARPET, Material.BLUE_CARPET,
            Material.BROWN_CARPET, Material.GREEN_CARPET, Material.RED_CARPET, Material.BLACK_CARPET,
            Material.MOSS_CARPET
    );

    private static final class ClickWindow {
        long startMs;
        int clicks;
    }

    private final MinxAegisPro plugin;
    private final Cache<UUID, ClickWindow> clickWindows;
    private volatile boolean enabled;

    public DupeGuard(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.clickWindows = Caffeine.newBuilder()
                .maximumSize(plugin.getConfigManager().getCacheMaxEntries())
                .expireAfterAccess(2, TimeUnit.MINUTES)
                .build();
        plugin.getPerfMonitor().registerCacheSizeSupplier(clickWindows::estimatedSize);
    }

    @Override
    public String getId() {
        return "dupe-guard";
    }

    @Override
    public String getName() {
        return "DupeGuard";
    }

    @Override
    public String getDescription() {
        return "Blocks rail, carpet, TNT, donkey/mule, bundle, book & packet dupes.";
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
    public void onPistonDupeMachine(BlockPistonExtendEvent event) {
        if (!enabled) {
            return;
        }
        boolean hasSlime = false;
        Material dupeMat = null;
        for (Block b : event.getBlocks()) {
            Material t = b.getType();
            if (t == Material.SLIME_BLOCK || t == Material.HONEY_BLOCK) {
                hasSlime = true;
            }
            if (DUPE_SENSITIVE_BLOCKS.contains(t)) {
                dupeMat = t;
            }
        }
        if (dupeMat != null && (hasSlime || dupeMat == Material.TNT || dupeMat.name().contains("RAIL") || dupeMat.name().contains("CARPET"))) {
            event.setCancelled(true);
            plugin.getInstantRollbackEngine().handleIncidentAndRollback(
                    "DupeMachine-" + dupeMat.name(),
                    event.getBlock().getLocation(),
                    "Piston dupe contraption detected (" + dupeMat.name() + ")"
            );
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTntDupeSpawn(EntitySpawnEvent event) {
        if (!enabled || !(event.getEntity() instanceof TNTPrimed tnt)) {
            return;
        }
        Block center = tnt.getLocation().getBlock();
        for (int ox = -1; ox <= 1; ox++) {
            for (int oy = -1; oy <= 1; oy++) {
                for (int oz = -1; oz <= 1; oz++) {
                    Material m = center.getRelative(ox, oy, oz).getType();
                    if (m == Material.SLIME_BLOCK || m == Material.HONEY_BLOCK || m == Material.MOVING_PISTON) {
                        event.setCancelled(true);
                        plugin.getInstantRollbackEngine().handleIncidentAndRollback(
                                "DupeMachine-TNT",
                                tnt.getLocation(),
                                "TNT piston-slime dupe blocked"
                        );
                        return;
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDonkeyPortalDupe(EntityPortalEvent event) {
        if (!enabled) {
            return;
        }
        Entity entity = event.getEntity();
        if (entity instanceof ChestedHorse chested && chested.isCarryingChest()) {
            if (!chested.getInventory().getViewers().isEmpty() || !chested.getPassengers().isEmpty()) {
                event.setCancelled(true);
                plugin.getViolationEngine().alertStaff("<red>Blocked ChestedHorse portal dupe attempt at " +
                        entity.getWorld().getName() + " " + entity.getLocation().getBlockX() + "," + entity.getLocation().getBlockZ() + "</red>");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClickSpam(InventoryClickEvent event) {
        if (!enabled || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (player.hasPermission("minxaegis.bypass")) {
            return;
        }
        long now = System.currentTimeMillis();
        ClickWindow cw = clickWindows.get(player.getUniqueId(), k -> new ClickWindow());
        if (now - cw.startMs >= 500L) {
            cw.startMs = now;
            cw.clicks = 1;
        } else {
            cw.clicks++;
            if (cw.clicks > plugin.getConfigManager().getMaxInventoryClicks500ms()) {
                event.setCancelled(true);
                plugin.getViolationEngine().flag(player, getName(), "Packet/Bundle-Dupe", 4, 10,
                        "clicks500ms=" + cw.clicks);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBookEdit(PlayerEditBookEvent event) {
        if (!enabled) {
            return;
        }
        Player player = event.getPlayer();
        BookMeta meta = event.getNewBookMeta();
        int pages = meta.getPageCount();
        if (pages > plugin.getConfigManager().getMaxBookPages()) {
            event.setCancelled(true);
            plugin.getViolationEngine().flag(player, getName(), "BookDupe-Pages", 6, 10, "pages=" + pages);
            return;
        }
        int chars = 0;
        for (int i = 1; i <= pages; i++) {
            String page = meta.getPage(i);
            chars += page.length();
            if (chars > plugin.getConfigManager().getMaxBookChars()) {
                event.setCancelled(true);
                plugin.getViolationEngine().flag(player, getName(), "BookDupe-NBT", 8, 10, "chars=" + chars);
                return;
            }
        }
    }
}
