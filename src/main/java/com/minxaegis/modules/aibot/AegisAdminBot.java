package com.minxaegis.modules.aibot;

import com.minxaegis.core.MinxAegisPro;
import com.minxaegis.core.SecurityModule;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class AegisAdminBot implements SecurityModule {
    private final MinxAegisPro plugin;
    private final MiniMessage mm = MiniMessage.miniMessage();
    private volatile boolean enabled;
    private volatile boolean visible;

    private BukkitTask patrolTask;
    private ArmorStand botEntity;
    private Location virtualLoc;
    private int playerCursor = 0;

    private volatile UUID investigatingPlayer;
    private volatile long investigateUntilMs;
    private volatile String currentTaskLabel = "Patrolling server";

    public AegisAdminBot(MinxAegisPro plugin) {
        this.plugin = plugin;
        this.enabled = plugin.getConfigManager().isModuleEnabled(getId(), true);
        this.visible = plugin.getConfigManager().isBotVisibleByDefault();
    }

    @Override
    public String getId() {
        return "aegis-bot";
    }

    @Override
    public String getName() {
        return "AegisAdminBot";
    }

    @Override
    public String getDescription() {
        return "24/7 lightweight flying operator AI patrolling players, caves & chunks.";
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
        if (patrolTask != null) {
            patrolTask.cancel();
        }
        if (!enabled) {
            return;
        }
        int period = plugin.getConfigManager().getBotPatrolIntervalTicks();
        patrolTask = Bukkit.getScheduler().runTaskTimer(plugin, this::patrolTick, period, period);
    }

    @Override
    public void onDisable() {
        if (patrolTask != null) {
            patrolTask.cancel();
            patrolTask = null;
        }
        removeEntity();
    }

    public boolean isVisible() {
        return visible;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
        if (!visible) {
            removeEntity();
        }
    }

    public String getCurrentTaskLabel() {
        return currentTaskLabel;
    }

    public Location getVirtualLocation() {
        return virtualLoc;
    }

    public void investigate(Player target, String reason) {
        if (!enabled || target == null || !target.isOnline()) {
            return;
        }
        this.investigatingPlayer = target.getUniqueId();
        this.investigateUntilMs = System.currentTimeMillis() + (plugin.getConfigManager().getBotInvestigateSeconds() * 1000L);
        this.currentTaskLabel = "Investigating " + target.getName() + " (" + reason + ")";
    }

    private void patrolTick() {
        if (!enabled) {
            return;
        }
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (players.isEmpty()) {
            currentTaskLabel = "Standby (0 players online)";
            removeEntity();
            return;
        }

        Location targetLoc = null;
        long now = System.currentTimeMillis();
        if (investigatingPlayer != null && now < investigateUntilMs) {
            Player target = Bukkit.getPlayer(investigatingPlayer);
            if (target != null && target.isOnline()) {
                targetLoc = target.getLocation().clone().add(1.8, 2.4, 1.8);
            } else {
                investigatingPlayer = null;
            }
        } else {
            investigatingPlayer = null;
            Player patrolled = players.get((playerCursor++) % players.size());
            if (playerCursor > 100_000) {
                playerCursor = 0;
            }
            Location pLoc = patrolled.getLocation();
            double angle = (now / 450.0) % (Math.PI * 2.0);
            targetLoc = pLoc.clone().add(Math.cos(angle) * 3.0, 2.5, Math.sin(angle) * 3.0);
            currentTaskLabel = (pLoc.getY() < 40 ? "Cave-patrolling " : "Monitoring ") + patrolled.getName();

            // Lightweight chunk entity density guard around patrolled player
            Chunk chunk = pLoc.getChunk();
            if (chunk.getEntities().length > plugin.getConfigManager().getMaxEntitiesPerChunk()) {
                plugin.getLagMachineGuard().forceImmediateScan();
            }
        }

        if (targetLoc == null || targetLoc.getWorld() == null) {
            return;
        }

        if (virtualLoc == null || virtualLoc.getWorld() != targetLoc.getWorld()) {
            virtualLoc = targetLoc.clone();
        } else {
            // Smooth glide toward target
            virtualLoc.add(
                    (targetLoc.getX() - virtualLoc.getX()) * 0.42,
                    (targetLoc.getY() - virtualLoc.getY()) * 0.42,
                    (targetLoc.getZ() - virtualLoc.getZ()) * 0.42
            );
            virtualLoc.setYaw((virtualLoc.getYaw() + 12.0f) % 360.0f);
        }

        if (visible) {
            syncEntity(virtualLoc);
        } else {
            removeEntity();
        }
    }

    private void syncEntity(Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        if (botEntity == null || !botEntity.isValid() || botEntity.getWorld() != world) {
            removeEntity();
            botEntity = (ArmorStand) world.spawnEntity(loc, EntityType.ARMOR_STAND);
            botEntity.setMarker(true);
            botEntity.setSmall(true);
            botEntity.setGravity(false);
            botEntity.setInvulnerable(true);
            botEntity.setSilent(true);
            botEntity.setPersistent(false);
            botEntity.setBasePlate(false);
            botEntity.setArms(true);
            botEntity.setCustomNameVisible(true);
            botEntity.customName(mm.deserialize("<gradient:#00f5d4:#00bbf9><bold>" + plugin.getConfigManager().getBotName() + "</bold></gradient> <gray>[AI]</gray>"));
            EntityEquipment eq = botEntity.getEquipment();
            if (eq != null) {
                eq.setHelmet(new ItemStack(Material.BEACON));
                eq.setChestplate(new ItemStack(Material.DIAMOND_CHESTPLATE));
            }
        } else {
            botEntity.teleport(loc);
        }
    }

    private void removeEntity() {
        if (botEntity != null) {
            if (botEntity.isValid()) {
                botEntity.remove();
            }
            botEntity = null;
        }
    }
}
