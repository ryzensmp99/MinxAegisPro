package com.minxaegis.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.minxaegis.core.ConfigManager;
import com.minxaegis.core.MinxAegisPro;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class DatabaseManager {
    public record BanRecord(UUID uuid, String playerName, String reason, String bannedBy, long expiresAt, long createdAt) {
        public boolean isPermanent() {
            return expiresAt <= 0L;
        }

        public boolean isExpired() {
            return expiresAt > 0L && System.currentTimeMillis() > expiresAt;
        }
    }

    public record IncidentRecord(long id, String type, String world, int x, int y, int z, String actorName, String summary, int rolledBackBlocks, long createdAt) {
    }

    public record RollbackSnapshotData(String world, int x, int y, int z, String oldMaterial, String oldBlockData) {
    }

    private final MinxAegisPro plugin;
    private final HikariDataSource dataSource;
    private final ThreadPoolExecutor asyncExecutor;
    private final Cache<UUID, BanRecord> activeBanCache;
    private final boolean h2Mode;

    public DatabaseManager(MinxAegisPro plugin) {
        this.plugin = plugin;
        ConfigManager cfg = plugin.getConfigManager();
        this.h2Mode = "h2".equalsIgnoreCase(cfg.getDatabaseType());

        if (!plugin.getDataFolder().exists()) {
            plugin.getDataFolder().mkdirs();
        }

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("MinxAegis-DB");
        hikari.setMaximumPoolSize(h2Mode ? cfg.getPoolSize() : 1);
        hikari.setMinimumIdle(1);
        hikari.setConnectionTimeout(10_000L);

        if (h2Mode) {
            File dbFile = new File(plugin.getDataFolder(), cfg.getH2File());
            hikari.setDriverClassName("org.h2.Driver");
            hikari.setJdbcUrl("jdbc:h2:file:" + dbFile.getAbsolutePath() + ";MODE=MySQL;DATABASE_TO_UPPER=false");
        } else {
            File dbFile = new File(plugin.getDataFolder(), cfg.getSqliteFile());
            hikari.setDriverClassName("org.sqlite.JDBC");
            hikari.setJdbcUrl("jdbc:sqlite:" + dbFile.getAbsolutePath());
            hikari.addDataSourceProperty("journal_mode", "WAL");
            hikari.addDataSourceProperty("synchronous", "NORMAL");
            hikari.addDataSourceProperty("busy_timeout", "5000");
        }

        this.dataSource = new HikariDataSource(hikari);
        int queueCap = cfg.getAsyncQueueCapacity();
        this.asyncExecutor = new ThreadPoolExecutor(
                1,
                h2Mode ? 2 : 1,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCap),
                r -> {
                    Thread t = new Thread(r, "MinxAegis-DB-Worker");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy()
        );

        this.activeBanCache = Caffeine.newBuilder()
                .maximumSize(cfg.getCacheMaxEntries())
                .expireAfterWrite(10, TimeUnit.MINUTES)
                .build();

        plugin.getPerfMonitor().registerCacheSizeSupplier(activeBanCache::estimatedSize);
        plugin.getPerfMonitor().setAsyncQueueSupplier(() -> asyncExecutor.getQueue().size());

        initSchema();
        preloadActiveBans();
    }

    private void initSchema() {
        String autoInc = h2Mode ? "BIGINT AUTO_INCREMENT PRIMARY KEY" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS aegis_bans (" +
                    "uuid VARCHAR(36) PRIMARY KEY, " +
                    "player_name VARCHAR(32) NOT NULL, " +
                    "reason TEXT NOT NULL, " +
                    "banned_by VARCHAR(64) NOT NULL, " +
                    "expires_at BIGINT NOT NULL, " +
                    "created_at BIGINT NOT NULL, " +
                    "active BOOLEAN NOT NULL)");

            st.execute("CREATE TABLE IF NOT EXISTS aegis_violations (" +
                    "id " + autoInc + ", " +
                    "uuid VARCHAR(36) NOT NULL, " +
                    "player_name VARCHAR(32) NOT NULL, " +
                    "module VARCHAR(32) NOT NULL, " +
                    "check_name VARCHAR(64) NOT NULL, " +
                    "vl INT NOT NULL, " +
                    "details TEXT, " +
                    "created_at BIGINT NOT NULL)");

            st.execute("CREATE TABLE IF NOT EXISTS aegis_incidents (" +
                    "id " + autoInc + ", " +
                    "type VARCHAR(32) NOT NULL, " +
                    "world VARCHAR(64) NOT NULL, " +
                    "x INT NOT NULL, " +
                    "y INT NOT NULL, " +
                    "z INT NOT NULL, " +
                    "actor_uuid VARCHAR(36), " +
                    "actor_name VARCHAR(32), " +
                    "summary TEXT NOT NULL, " +
                    "rolled_back_blocks INT NOT NULL, " +
                    "created_at BIGINT NOT NULL)");

            st.execute("CREATE TABLE IF NOT EXISTS aegis_rollbacks (" +
                    "id " + autoInc + ", " +
                    "incident_id BIGINT NOT NULL, " +
                    "world VARCHAR(64) NOT NULL, " +
                    "x INT NOT NULL, " +
                    "y INT NOT NULL, " +
                    "z INT NOT NULL, " +
                    "old_material VARCHAR(64) NOT NULL, " +
                    "old_block_data TEXT NOT NULL, " +
                    "created_at BIGINT NOT NULL)");
        } catch (SQLException e) {
            plugin.getLogger().severe("Failed to initialize database schema: " + e.getMessage());
        }
    }

    private void preloadActiveBans() {
        long now = System.currentTimeMillis();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT uuid, player_name, reason, banned_by, expires_at, created_at FROM aegis_bans WHERE active = TRUE");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long expiresAt = rs.getLong("expires_at");
                if (expiresAt <= 0L || expiresAt > now) {
                    UUID uuid = UUID.fromString(rs.getString("uuid"));
                    activeBanCache.put(uuid, new BanRecord(
                            uuid,
                            rs.getString("player_name"),
                            rs.getString("reason"),
                            rs.getString("banned_by"),
                            expiresAt,
                            rs.getLong("created_at")
                    ));
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to preload bans: " + e.getMessage());
        }
    }

    public BanRecord getCachedBan(UUID uuid) {
        BanRecord record = activeBanCache.getIfPresent(uuid);
        if (record != null && record.isExpired()) {
            activeBanCache.invalidate(uuid);
            unbanAsync(uuid.toString());
            return null;
        }
        return record;
    }

    public void logViolationAsync(UUID uuid, String playerName, String module, String checkName, int vl, String details) {
        long now = System.currentTimeMillis();
        asyncExecutor.execute(() -> {
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO aegis_violations (uuid, player_name, module, check_name, vl, details, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, uuid.toString());
                ps.setString(2, playerName);
                ps.setString(3, module);
                ps.setString(4, checkName);
                ps.setInt(5, vl);
                ps.setString(6, details);
                ps.setLong(7, now);
                ps.executeUpdate();
            } catch (SQLException e) {
                plugin.getLogger().warning("Async violation log error: " + e.getMessage());
            }
        });
    }

    public void recordBanAsync(UUID uuid, String playerName, String reason, String bannedBy, long expiresAt) {
        long now = System.currentTimeMillis();
        BanRecord record = new BanRecord(uuid, playerName, reason, bannedBy, expiresAt, now);
        activeBanCache.put(uuid, record);

        asyncExecutor.execute(() -> {
            try (Connection conn = dataSource.getConnection()) {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM aegis_bans WHERE uuid = ?")) {
                    del.setString(1, uuid.toString());
                    del.executeUpdate();
                }
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO aegis_bans (uuid, player_name, reason, banned_by, expires_at, created_at, active) VALUES (?, ?, ?, ?, ?, ?, TRUE)")) {
                    ins.setString(1, uuid.toString());
                    ins.setString(2, playerName);
                    ins.setString(3, reason);
                    ins.setString(4, bannedBy);
                    ins.setLong(5, expiresAt);
                    ins.setLong(6, now);
                    ins.executeUpdate();
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("Async ban write error: " + e.getMessage());
            }
        });
    }

    public CompletableFuture<Boolean> unbanAsync(String identifier) {
        String target = identifier.trim();
        try {
            UUID uuid = UUID.fromString(target);
            activeBanCache.invalidate(uuid);
        } catch (IllegalArgumentException ignored) {
            String lower = target.toLowerCase(Locale.ROOT);
            activeBanCache.asMap().entrySet().removeIf(e -> e.getValue().playerName().toLowerCase(Locale.ROOT).equals(lower));
        }

        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "UPDATE aegis_bans SET active = FALSE WHERE active = TRUE AND (LOWER(player_name) = LOWER(?) OR uuid = ?)")) {
                ps.setString(1, target);
                ps.setString(2, target);
                return ps.executeUpdate() > 0;
            } catch (SQLException e) {
                plugin.getLogger().warning("Async unban error: " + e.getMessage());
                return false;
            }
        }, asyncExecutor);
    }

    public CompletableFuture<List<BanRecord>> getActiveBansAsync(int limit) {
        return CompletableFuture.supplyAsync(() -> {
            List<BanRecord> list = new ArrayList<>();
            long now = System.currentTimeMillis();
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT uuid, player_name, reason, banned_by, expires_at, created_at FROM aegis_bans WHERE active = TRUE ORDER BY created_at DESC LIMIT ?")) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long exp = rs.getLong("expires_at");
                        if (exp <= 0L || exp > now) {
                            list.add(new BanRecord(
                                    UUID.fromString(rs.getString("uuid")),
                                    rs.getString("player_name"),
                                    rs.getString("reason"),
                                    rs.getString("banned_by"),
                                    exp,
                                    rs.getLong("created_at")
                            ));
                        }
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("Failed to query bans: " + e.getMessage());
            }
            return list;
        }, asyncExecutor);
    }

    public void logIncidentAndRollbackAsync(String type, String world, int x, int y, int z,
                                            UUID actorUuid, String actorName, String summary,
                                            List<RollbackSnapshotData> snapshots) {
        long now = System.currentTimeMillis();
        asyncExecutor.execute(() -> {
            try (Connection conn = dataSource.getConnection()) {
                conn.setAutoCommit(false);
                long incidentId = -1L;
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO aegis_incidents (type, world, x, y, z, actor_uuid, actor_name, summary, rolled_back_blocks, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, type);
                    ps.setString(2, world);
                    ps.setInt(3, x);
                    ps.setInt(4, y);
                    ps.setInt(5, z);
                    ps.setString(6, actorUuid != null ? actorUuid.toString() : null);
                    ps.setString(7, actorName);
                    ps.setString(8, summary);
                    ps.setInt(9, snapshots.size());
                    ps.setLong(10, now);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        if (keys.next()) {
                            incidentId = keys.getLong(1);
                        }
                    }
                }

                if (!snapshots.isEmpty()) {
                    try (PreparedStatement rb = conn.prepareStatement(
                            "INSERT INTO aegis_rollbacks (incident_id, world, x, y, z, old_material, old_block_data, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                        for (RollbackSnapshotData s : snapshots) {
                            rb.setLong(1, incidentId);
                            rb.setString(2, s.world());
                            rb.setInt(3, s.x());
                            rb.setInt(4, s.y());
                            rb.setInt(5, s.z());
                            rb.setString(6, s.oldMaterial());
                            rb.setString(7, s.oldBlockData());
                            rb.setLong(8, now);
                            rb.addBatch();
                        }
                        rb.executeBatch();
                    }
                }
                conn.commit();
            } catch (SQLException e) {
                plugin.getLogger().warning("Failed to write rollback incident: " + e.getMessage());
            }
        });
    }

    public CompletableFuture<List<IncidentRecord>> getRecentIncidentsAsync(int limit) {
        return CompletableFuture.supplyAsync(() -> {
            List<IncidentRecord> list = new ArrayList<>();
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "SELECT id, type, world, x, y, z, actor_name, summary, rolled_back_blocks, created_at FROM aegis_incidents ORDER BY created_at DESC LIMIT ?")) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        list.add(new IncidentRecord(
                                rs.getLong("id"),
                                rs.getString("type"),
                                rs.getString("world"),
                                rs.getInt("x"),
                                rs.getInt("y"),
                                rs.getInt("z"),
                                rs.getString("actor_name"),
                                rs.getString("summary"),
                                rs.getInt("rolled_back_blocks"),
                                rs.getLong("created_at")
                        ));
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("Failed to query incidents: " + e.getMessage());
            }
            return list;
        }, asyncExecutor);
    }

    public ExecutorService getAsyncExecutor() {
        return asyncExecutor;
    }

    public void shutdown() {
        asyncExecutor.shutdown();
        try {
            if (!asyncExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                asyncExecutor.shutdownNow();
            }
        } catch (InterruptedException ignored) {
            asyncExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
