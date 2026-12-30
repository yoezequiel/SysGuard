package dev.sysguard;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** SQLite en un único hilo propio: ninguna consulta toca el hilo principal. */
public final class Database {
    public record PlayerData(UUID uuid, String name, String ip, long firstSeen, long lastSeen,
                             int weight, boolean staff) {}

    public record Punishment(long id, String type, UUID target, String targetName, String ip, String staffName,
                             String reason, long created, long expires, boolean active, String removedBy) {
        public boolean isActive() { return active && (expires == 0 || expires > System.currentTimeMillis()); }
    }

    public record Report(long id, UUID reporter, String reporterName, UUID target, String targetName,
                         String reason, long created, String status, String handler,
                         String world, double x, double y, double z) {}

    public record Note(long id, UUID target, String author, String text, long created) {}

    /** Acción que espera a que el jugador vuelva. weight es el de quien la pidió. */
    public record Pending(String action, String value, String staffName, int weight, long created) {}

    private interface Query<T> { T run() throws SQLException; }

    private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }

    private final Connection connection;
    private final Logger logger;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SysGuard-DB");
        t.setDaemon(true);
        return t;
    });

    public Database(File file, Logger logger) throws Exception {
        this.logger = logger;
        file.getParentFile().mkdirs();
        Class.forName("org.sqlite.JDBC");
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement s = connection.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("CREATE TABLE IF NOT EXISTS players(uuid TEXT PRIMARY KEY, name TEXT, ip TEXT,"
                    + " first_seen INTEGER, last_seen INTEGER, weight INTEGER, staff INTEGER)");
            s.execute("CREATE INDEX IF NOT EXISTS players_name ON players(name COLLATE NOCASE)");
            s.execute("CREATE INDEX IF NOT EXISTS players_ip ON players(ip)");
            s.execute("CREATE TABLE IF NOT EXISTS punishments(id INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT,"
                    + " target TEXT, target_name TEXT, ip TEXT, staff_name TEXT, reason TEXT, created INTEGER,"
                    + " expires INTEGER, active INTEGER, removed_by TEXT)");
            s.execute("CREATE INDEX IF NOT EXISTS punishments_target ON punishments(target, type, active)");
            s.execute("CREATE TABLE IF NOT EXISTS reports(id INTEGER PRIMARY KEY AUTOINCREMENT, reporter TEXT,"
                    + " reporter_name TEXT, target TEXT, target_name TEXT, reason TEXT, created INTEGER,"
                    + " status TEXT, handler TEXT, world TEXT, x REAL, y REAL, z REAL)");
            s.execute("CREATE TABLE IF NOT EXISTS notes(id INTEGER PRIMARY KEY AUTOINCREMENT, target TEXT,"
                    + " author TEXT, text TEXT, created INTEGER)");
            s.execute("CREATE TABLE IF NOT EXISTS flags(uuid TEXT, flag TEXT, PRIMARY KEY(uuid, flag))");
            s.execute("CREATE TABLE IF NOT EXISTS pending(uuid TEXT, action TEXT, value TEXT, staff_name TEXT,"
                    + " weight INTEGER, created INTEGER, PRIMARY KEY(uuid, action))");
        }
    }

    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) logger.warning("DB: tareas sin terminar / unfinished");
            connection.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (SQLException e) {
            logger.log(Level.WARNING, "DB close", e);
        }
    }

    public void run(Runnable task) {
        if (!executor.isShutdown()) executor.execute(task);
    }

    private <T> CompletableFuture<T> submit(Query<T> query) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return query.run();
            } catch (SQLException e) {
                logger.log(Level.SEVERE, "SQL", e);
                throw new IllegalStateException(e);
            }
        }, executor);
    }

    private PreparedStatement prepare(String sql, Object... params) throws SQLException {
        PreparedStatement st = connection.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            st.setObject(i + 1, p instanceof UUID ? p.toString() : p instanceof Boolean b ? (b ? 1 : 0) : p);
        }
        return st;
    }

    private CompletableFuture<Integer> update(String sql, Object... params) {
        return submit(() -> {
            try (PreparedStatement st = prepare(sql, params)) {
                return st.executeUpdate();
            }
        });
    }

    private CompletableFuture<Long> insert(String sql, Object... params) {
        return submit(() -> {
            try (PreparedStatement st = prepare(sql, params)) {
                st.executeUpdate();
                try (Statement s = connection.createStatement();
                     ResultSet rs = s.executeQuery("SELECT last_insert_rowid()")) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        });
    }

    private <T> CompletableFuture<List<T>> list(Mapper<T> mapper, String sql, Object... params) {
        return submit(() -> {
            try (PreparedStatement st = prepare(sql, params); ResultSet rs = st.executeQuery()) {
                List<T> out = new ArrayList<>();
                while (rs.next()) out.add(mapper.map(rs));
                return out;
            }
        });
    }

    private <T> CompletableFuture<T> first(Mapper<T> mapper, String sql, Object... params) {
        return list(mapper, sql, params).thenApply(l -> l.isEmpty() ? null : l.get(0));
    }

    // ---- Jugadores ----
    private static PlayerData player(ResultSet r) throws SQLException {
        return new PlayerData(UUID.fromString(r.getString("uuid")), r.getString("name"), r.getString("ip"),
                r.getLong("first_seen"), r.getLong("last_seen"), r.getInt("weight"), r.getInt("staff") == 1);
    }

    public void savePlayer(UUID uuid, String name, String ip, int weight, boolean staff) {
        long now = System.currentTimeMillis();
        update("INSERT INTO players VALUES(?,?,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,"
                        + " ip=excluded.ip, last_seen=excluded.last_seen, weight=excluded.weight, staff=excluded.staff",
                uuid, name, ip, now, now, weight, staff);
    }

    public CompletableFuture<PlayerData> playerByName(String name) {
        return first(Database::player,
                "SELECT * FROM players WHERE name=? COLLATE NOCASE ORDER BY last_seen DESC LIMIT 1", name);
    }

    public CompletableFuture<PlayerData> playerById(UUID uuid) {
        return first(Database::player, "SELECT * FROM players WHERE uuid=?", uuid);
    }

    public CompletableFuture<List<PlayerData>> recentPlayers(int limit) {
        return list(Database::player, "SELECT * FROM players ORDER BY last_seen DESC LIMIT ?", limit);
    }

    public CompletableFuture<List<PlayerData>> alts(UUID uuid) {
        return list(Database::player, "SELECT * FROM players WHERE uuid<>? AND ip<>'' AND ip="
                + "(SELECT ip FROM players WHERE uuid=?) ORDER BY last_seen DESC LIMIT 45", uuid, uuid);
    }

    public CompletableFuture<List<PlayerData>> playersByIp(String ip) {
        return list(Database::player, "SELECT * FROM players WHERE ip=?", ip);
    }

    // ---- Sanciones ----
    private static Punishment punishment(ResultSet r) throws SQLException {
        return new Punishment(r.getLong("id"), r.getString("type"), UUID.fromString(r.getString("target")),
                r.getString("target_name"), r.getString("ip"), r.getString("staff_name"), r.getString("reason"),
                r.getLong("created"), r.getLong("expires"), r.getInt("active") == 1, r.getString("removed_by"));
    }

    private static final String ACTIVE = "active=1 AND (expires=0 OR expires>?)";

    public CompletableFuture<Long> addPunishment(String type, UUID target, String targetName, String ip,
                                                 String staffName, String reason, long expires, boolean active) {
        return insert("INSERT INTO punishments(type,target,target_name,ip,staff_name,reason,created,expires,active)"
                        + " VALUES(?,?,?,?,?,?,?,?,?)",
                type, target, targetName, ip, staffName, reason, System.currentTimeMillis(), expires, active);
    }

    public CompletableFuture<List<Punishment>> history(UUID target) {
        return list(Database::punishment, "SELECT * FROM punishments WHERE target=? ORDER BY id DESC LIMIT 450", target);
    }

    public CompletableFuture<List<Punishment>> activePunishments() {
        return list(Database::punishment, "SELECT * FROM punishments WHERE " + ACTIVE + " ORDER BY id DESC LIMIT 450",
                System.currentTimeMillis());
    }

    public CompletableFuture<Punishment> punishmentById(long id) {
        return first(Database::punishment, "SELECT * FROM punishments WHERE id=?", id);
    }

    public CompletableFuture<Punishment> activeMute(UUID target) {
        return first(Database::punishment, "SELECT * FROM punishments WHERE target=? AND type='MUTE' AND " + ACTIVE
                + " ORDER BY id DESC LIMIT 1", target, System.currentTimeMillis());
    }

    /** Sin filtro de fecha: con el tiempo offline sin contar, la condena puede seguir pendiente. */
    public CompletableFuture<Punishment> activeJail(UUID target) {
        return first(Database::punishment,
                "SELECT * FROM punishments WHERE target=? AND type='JAIL' AND active=1 ORDER BY id DESC LIMIT 1", target);
    }

    public CompletableFuture<Integer> unjail(UUID target, String removedBy) {
        return update("UPDATE punishments SET active=0, removed_by=? WHERE target=? AND type='JAIL' AND active=1",
                removedBy, target);
    }

    /** Nuevo vencimiento (para reiniciar el reloj de una condena que todavía no empezó). */
    public void setExpires(long id, long expires) {
        update("UPDATE punishments SET expires=? WHERE id=? AND expires>0", expires, id);
    }

    public void extend(long id, long millis) {
        update("UPDATE punishments SET expires=expires+? WHERE id=? AND expires>0", millis, id);
    }

    public CompletableFuture<Punishment> activeBan(UUID target, String ip) {
        return first(Database::punishment, "SELECT * FROM punishments WHERE ((target=? AND type IN ('BAN','IPBAN'))"
                        + " OR (type='IPBAN' AND ip<>'' AND ip=?)) AND " + ACTIVE + " ORDER BY id DESC LIMIT 1",
                target, ip, System.currentTimeMillis());
    }

    public CompletableFuture<Integer> deactivate(UUID target, String removedBy, String... types) {
        String in = "'" + String.join("','", types) + "'"; // constantes internas, nunca texto del usuario
        return update("UPDATE punishments SET active=0, removed_by=? WHERE target=? AND type IN (" + in + ") AND "
                + ACTIVE, removedBy, target, System.currentTimeMillis());
    }

    public CompletableFuture<Integer> deactivateIp(String ip, String removedBy) {
        return update("UPDATE punishments SET active=0, removed_by=? WHERE type='IPBAN' AND ip=? AND active=1",
                removedBy, ip);
    }

    public CompletableFuture<Integer> deactivateId(long id, String removedBy) {
        return update("UPDATE punishments SET active=0, removed_by=? WHERE id=? AND active=1", removedBy, id);
    }

    // ---- Reportes ----
    private static Report report(ResultSet r) throws SQLException {
        return new Report(r.getLong("id"), UUID.fromString(r.getString("reporter")), r.getString("reporter_name"),
                UUID.fromString(r.getString("target")), r.getString("target_name"), r.getString("reason"),
                r.getLong("created"), r.getString("status"), r.getString("handler"), r.getString("world"),
                r.getDouble("x"), r.getDouble("y"), r.getDouble("z"));
    }

    public CompletableFuture<Long> addReport(UUID reporter, String reporterName, UUID target, String targetName,
                                             String reason, String world, double x, double y, double z) {
        return insert("INSERT INTO reports(reporter,reporter_name,target,target_name,reason,created,status,handler,"
                        + "world,x,y,z) VALUES(?,?,?,?,?,?,'OPEN','',?,?,?,?)",
                reporter, reporterName, target, targetName, reason, System.currentTimeMillis(), world, x, y, z);
    }

    public CompletableFuture<List<Report>> pendingReports() {
        return list(Database::report, "SELECT * FROM reports WHERE status IN ('OPEN','CLAIMED') ORDER BY id LIMIT 450");
    }

    public CompletableFuture<Report> reportById(long id) {
        return first(Database::report, "SELECT * FROM reports WHERE id=?", id);
    }

    public CompletableFuture<Integer> setReport(long id, String status, String handler) {
        return update("UPDATE reports SET status=?, handler=? WHERE id=? AND status IN ('OPEN','CLAIMED')",
                status, handler, id);
    }

    // ---- Notas ----
    public CompletableFuture<Long> addNote(UUID target, String author, String text) {
        return insert("INSERT INTO notes(target,author,text,created) VALUES(?,?,?,?)",
                target, author, text, System.currentTimeMillis());
    }

    public CompletableFuture<List<Note>> notes(UUID target) {
        return list(r -> new Note(r.getLong("id"), UUID.fromString(r.getString("target")), r.getString("author"),
                        r.getString("text"), r.getLong("created")),
                "SELECT * FROM notes WHERE target=? ORDER BY id DESC LIMIT 450", target);
    }

    public CompletableFuture<Integer> deleteNote(long id, UUID target) {
        return update("DELETE FROM notes WHERE id=? AND target=?", id, target);
    }

    // ---- Acciones pendientes ----
    public CompletableFuture<Integer> addPending(UUID uuid, String action, String value, String staffName, int weight) {
        return update("INSERT OR REPLACE INTO pending VALUES(?,?,?,?,?,?)",
                uuid, action, value, staffName, weight, System.currentTimeMillis());
    }

    public CompletableFuture<List<Pending>> pending(UUID uuid) {
        return list(r -> new Pending(r.getString("action"), r.getString("value"), r.getString("staff_name"),
                        r.getInt("weight"), r.getLong("created")),
                "SELECT * FROM pending WHERE uuid=? ORDER BY created, rowid", uuid);
    }

    public CompletableFuture<Integer> deletePending(UUID uuid, String action) {
        return update("DELETE FROM pending WHERE uuid=? AND action=?", uuid, action);
    }

    // ---- Estados persistentes ----
    public CompletableFuture<List<String>> flags(UUID uuid) {
        return list(r -> r.getString(1), "SELECT flag FROM flags WHERE uuid=?", uuid);
    }

    public void setFlag(UUID uuid, String flag, boolean value) {
        if (value) update("INSERT OR IGNORE INTO flags VALUES(?,?)", uuid, flag);
        else update("DELETE FROM flags WHERE uuid=? AND flag=?", uuid, flag);
    }
}
