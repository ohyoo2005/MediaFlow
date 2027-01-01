package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/** Best-effort run history. No method throws: failures turn into "history unavailable". */
public final class RunStore {

    public enum Status { RUNNING, SUCCESS, DEGRADED, FAILED, CANCELLED, INTERRUPTED }

    /** @param finishedAt epoch millis, or 0 while running */
    public record Run(long id, String trigger, Status status, long startedAt, long finishedAt,
                      int candidates, int published, String detail) {}

    private static final System.Logger LOG = System.getLogger(RunStore.class.getName());
    private static final int SCHEMA_VERSION = 1;
    private static final int RETAINED = 200;
    private static final int SQLITE_CORRUPT = 11;
    private static final int SQLITE_NOTADB = 26;

    private final String url;
    private final Clock clock;
    private final boolean usable;
    private volatile boolean healthy;

    public RunStore(Path database, Clock clock) {
        this.url = "jdbc:sqlite:" + database.toAbsolutePath();
        this.clock = clock;
        this.usable = initialize(database);
        this.healthy = usable;
    }

    private boolean initialize(Path database) {
        try {
            Files.createDirectories(database.toAbsolutePath().getParent());
            try {
                return migrate();
            } catch (SQLException e) {
                // only proven corruption is quarantined; a full disk or bad permissions must not discard data
                int code = e.getErrorCode() & 0xff;
                if (code != SQLITE_CORRUPT && code != SQLITE_NOTADB) throw e;
                Path aside = database.resolveSibling(database.getFileName() + ".corrupt-" + clock.millis());
                Files.move(database, aside, StandardCopyOption.ATOMIC_MOVE);
                LOG.log(System.Logger.Level.WARNING, "corrupt history database moved to " + aside);
                return migrate();
            }
        } catch (IOException | SQLException e) {
            LOG.log(System.Logger.Level.WARNING, "run history unavailable: " + e.getMessage());
            return false;
        }
    }

    private boolean migrate() throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            int version;
            try (var rows = statement.executeQuery("PRAGMA user_version")) {
                version = rows.next() ? rows.getInt(1) : 0;
            }
            if (version > SCHEMA_VERSION) {
                LOG.log(System.Logger.Level.WARNING, "history database is newer than this program; leaving it alone");
                return false;
            }
            connection.setAutoCommit(false);
            if (version < 1) {
                statement.execute("CREATE TABLE IF NOT EXISTS runs (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + "trigger_name TEXT NOT NULL, status TEXT NOT NULL, started_at INTEGER NOT NULL, "
                        + "finished_at INTEGER NOT NULL DEFAULT 0, candidates INTEGER NOT NULL DEFAULT 0, "
                        + "published INTEGER NOT NULL DEFAULT 0, detail TEXT NOT NULL DEFAULT '')");
                statement.execute("PRAGMA user_version = 1");
            }
            statement.executeUpdate("UPDATE runs SET status = 'INTERRUPTED' WHERE status = 'RUNNING'");
            connection.commit();
            return true;
        }
    }

    private Connection connect() throws SQLException {
        var settings = new Properties();
        settings.setProperty("busy_timeout", "5000"); // given up front, so reading executes nothing else
        return DriverManager.getConnection(url, settings);
    }

    public boolean available() {
        return healthy;
    }

    // reading and writing have their own types, so that what only reads can be seen to change nothing
    private interface Reading<T> {
        T from(Connection connection) throws SQLException;
    }

    private interface Writing<T> {
        T to(Connection connection) throws SQLException;
    }

    private <T> T read(T fallback, Reading<T> reading) {
        if (!usable) return fallback;
        try (var connection = connect()) {
            return worked(reading.from(connection));
        } catch (SQLException e) {
            return broken(fallback, e);
        }
    }

    private <T> T write(T fallback, Writing<T> writing) {
        if (!usable) return fallback;
        try (var connection = connect()) {
            return worked(writing.to(connection));
        } catch (SQLException e) {
            return broken(fallback, e);
        }
    }

    private <T> T worked(T result) {
        healthy = true;
        return result;
    }

    private <T> T broken(T fallback, SQLException e) {
        healthy = false;
        LOG.log(System.Logger.Level.WARNING, "run history operation failed: " + e.getMessage());
        return fallback;
    }

    /** @return the new id, or 0 when history is unavailable */
    public long start(String trigger) {
        return write(0L, connection -> {
            try (var insert = connection.prepareStatement(
                    "INSERT INTO runs (trigger_name, status, started_at) VALUES (?, 'RUNNING', ?) RETURNING id")) {
                insert.setString(1, trigger);
                insert.setLong(2, clock.millis());
                long id;
                try (var rows = insert.executeQuery()) {
                    id = rows.next() ? rows.getLong(1) : 0;
                }
                try (var prune = connection.prepareStatement("DELETE FROM runs WHERE id <= ?")) {
                    prune.setLong(1, id - RETAINED);
                    prune.executeUpdate();
                }
                return id;
            }
        });
    }

    public void finish(long id, Status status, int candidates, int published, String detail) {
        if (id == 0) return;
        write(0, connection -> {
            try (var update = connection.prepareStatement("UPDATE runs SET status = ?, finished_at = ?, "
                    + "candidates = ?, published = ?, detail = ? WHERE id = ?")) {
                update.setString(1, status.name());
                update.setLong(2, clock.millis());
                update.setInt(3, candidates);
                update.setInt(4, published);
                update.setString(5, detail);
                update.setLong(6, id);
                return update.executeUpdate();
            }
        });
    }

    public List<Run> recent(int limit) {
        return read(List.of(), connection -> {
            try (var select = connection.prepareStatement("SELECT * FROM runs ORDER BY id DESC LIMIT ?")) {
                select.setInt(1, Math.min(limit, RETAINED));
                try (var rows = select.executeQuery()) {
                    var runs = new ArrayList<Run>();
                    while (rows.next()) runs.add(map(rows));
                    return runs;
                }
            }
        });
    }

    public Optional<Run> find(long id) {
        return read(Optional.empty(), connection -> {
            try (var select = connection.prepareStatement("SELECT * FROM runs WHERE id = ?")) {
                select.setLong(1, id);
                try (var rows = select.executeQuery()) {
                    return rows.next() ? Optional.of(map(rows)) : Optional.<Run>empty();
                }
            }
        });
    }

    private static Run map(ResultSet rows) throws SQLException {
        return new Run(rows.getLong("id"), rows.getString("trigger_name"), Status.valueOf(rows.getString("status")),
                rows.getLong("started_at"), rows.getLong("finished_at"), rows.getInt("candidates"),
                rows.getInt("published"), rows.getString("detail"));
    }
}
