package com.minxaegis.core;

import com.minxaegis.commands.AegisCommand;
import com.minxaegis.database.DatabaseManager;
import com.minxaegis.gui.AegisMasterGUI;
import com.minxaegis.modules.aibot.AegisAdminBot;
import com.minxaegis.modules.aibot.BotChatAI;
import com.minxaegis.modules.anticheat.AntiXRayShield;
import com.minxaegis.modules.anticheat.ClientBlocker;
import com.minxaegis.modules.anticheat.CombatGuard;
import com.minxaegis.modules.anticheat.MovementGuard;
import com.minxaegis.modules.anticheat.StealthHeuristicEngine;
import com.minxaegis.modules.anticheat.ViolationEngine;
import com.minxaegis.modules.antilag.DupeGuard;
import com.minxaegis.modules.antilag.InstantRollbackEngine;
import com.minxaegis.modules.antilag.LagMachineGuard;
import com.minxaegis.modules.discord.DiscordSecurityBot;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.Listener;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

public final class MinxAegisPro extends JavaPlugin {
    private ConfigManager configManager;
    private PerfMonitor perfMonitor;
    private DatabaseManager databaseManager;
    private ViolationEngine violationEngine;
    private InstantRollbackEngine instantRollbackEngine;
    private LagMachineGuard lagMachineGuard;
    private AegisAdminBot aegisAdminBot;
    private BotChatAI botChatAI;
    private DiscordSecurityBot discordSecurityBot;
    private AegisMasterGUI masterGUI;

    private final Map<String, SecurityModule> modules = new LinkedHashMap<>();

    @Override
    public void onEnable() {
        this.configManager = new ConfigManager(this);
        this.perfMonitor = new PerfMonitor();
        this.databaseManager = new DatabaseManager(this);
        this.violationEngine = new ViolationEngine(this);

        this.instantRollbackEngine = new InstantRollbackEngine(this);
        this.lagMachineGuard = new LagMachineGuard(this);
        DupeGuard dupeGuard = new DupeGuard(this);

        MovementGuard movementGuard = new MovementGuard(this);
        CombatGuard combatGuard = new CombatGuard(this);
        AntiXRayShield antiXRayShield = new AntiXRayShield(this);
        StealthHeuristicEngine stealthEngine = new StealthHeuristicEngine(this);
        ClientBlocker clientBlocker = new ClientBlocker(this);

        this.aegisAdminBot = new AegisAdminBot(this);
        this.botChatAI = new BotChatAI(this);
        TamperGuard tamperGuard = new TamperGuard(this);
        this.discordSecurityBot = new DiscordSecurityBot(this);
        this.masterGUI = new AegisMasterGUI(this);

        registerModule(movementGuard);
        registerModule(combatGuard);
        registerModule(antiXRayShield);
        registerModule(stealthEngine);
        registerModule(clientBlocker);
        registerModule(lagMachineGuard);
        registerModule(dupeGuard);
        registerModule(instantRollbackEngine);
        registerModule(aegisAdminBot);
        registerModule(botChatAI);
        registerModule(tamperGuard);
        registerModule(discordSecurityBot);

        PluginManager pm = Bukkit.getPluginManager();
        pm.registerEvents(violationEngine, this);
        pm.registerEvents(masterGUI, this);
        for (SecurityModule mod : modules.values()) {
            if (mod instanceof Listener listener) {
                pm.registerEvents(listener, this);
            }
            if (mod.isEnabled()) {
                mod.onEnable();
            }
        }

        PluginCommand cmd = getCommand("aegis");
        if (cmd != null) {
            AegisCommand aegisCmd = new AegisCommand(this);
            cmd.setExecutor(aegisCmd);
            cmd.setTabCompleter(aegisCmd);
        }

        getLogger().info("MinxAegisPro v" + getPluginMeta().getVersion() + " enabled with zero-lag async architecture.");
    }

    @Override
    public void onDisable() {
        for (SecurityModule mod : modules.values()) {
            try {
                mod.onDisable();
            } catch (Exception e) {
                getLogger().warning("Error disabling module " + mod.getName() + ": " + e.getMessage());
            }
        }
        if (databaseManager != null) {
            databaseManager.shutdown();
        }
        getLogger().info("MinxAegisPro disabled cleanly.");
    }

    private void registerModule(SecurityModule module) {
        modules.put(module.getId(), module);
    }

    public Collection<SecurityModule> getModules() {
        return modules.values();
    }

    public SecurityModule getModule(String id) {
        return modules.get(id);
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public PerfMonitor getPerfMonitor() {
        return perfMonitor;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public ViolationEngine getViolationEngine() {
        return violationEngine;
    }

    public InstantRollbackEngine getInstantRollbackEngine() {
        return instantRollbackEngine;
    }

    public LagMachineGuard getLagMachineGuard() {
        return lagMachineGuard;
    }

    public AegisAdminBot getAegisAdminBot() {
        return aegisAdminBot;
    }

    public BotChatAI getBotChatAI() {
        return botChatAI;
    }

    public DiscordSecurityBot getDiscordSecurityBot() {
        return discordSecurityBot;
    }

    public AegisMasterGUI getMasterGUI() {
        return masterGUI;
    }
}
