package nextcp.db;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.h2.tools.RunScript;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maintains a validated logical backup without replacing the last good copy on failure. */
final class DatabaseBackup implements AutoCloseable
{
    private static final Logger log = LoggerFactory.getLogger(DatabaseBackup.class);
    private static final Duration INTERVAL = Duration.ofHours(24);
    private final String url;
    private final Path backup;
    private final ScheduledExecutorService executor;

    DatabaseBackup(String filename)
    {
        url = "jdbc:h2:" + filename;
        backup = Path.of(filename + ".backup.sql").toAbsolutePath();
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "database-backup");
            thread.setDaemon(true);
            return thread;
        });
    }

    Path backupPath() { return backup; }

    void start(boolean recovered)
    {
        long delay = INTERVAL.toMillis();
        try
        {
            if (!recovered && (!Files.exists(backup) || Files.getLastModifiedTime(backup).toInstant().plus(INTERVAL).isBefore(Instant.now())))
            {
                delay = 0;
            }
            else if (!recovered && Files.exists(backup))
            {
                delay = Math.max(0, Duration.between(Instant.now(), Files.getLastModifiedTime(backup).toInstant().plus(INTERVAL)).toMillis());
            }
        }
        catch (IOException e)
        {
            log.warn("Cannot inspect database backup {}", backup, e);
        }
        executor.scheduleWithFixedDelay(this::backupSafely, delay, INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
    }

    void backupSafely()
    {
        Path temporary = null;
        try
        {
            temporary = Files.createTempFile(backup.getParent(), backup.getFileName().toString(), ".tmp");
            try (Connection connection = DriverManager.getConnection(url, "sa", "");
                 PreparedStatement statement = connection.prepareStatement("SCRIPT TO ?"))
            {
                statement.setString(1, temporary.toString());
                statement.execute();
            }
            validate(temporary);
            try
            {
                Files.move(temporary, backup, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e)
            {
                Files.move(temporary, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            log.info("Database backup saved to {}", backup);
        }
        catch (Exception e)
        {
            log.error("Database backup failed; the previous backup was retained", e);
        }
        finally
        {
            if (temporary != null)
            {
                try { Files.deleteIfExists(temporary); } catch (IOException e) { log.warn("Cannot remove temporary backup {}", temporary, e); }
            }
        }
    }

    static void validate(Path script) throws SQLException, IOException
    {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:backup_validation_" + UUID.randomUUID(), "sa", "");
             Reader reader = Files.newBufferedReader(script, StandardCharsets.UTF_8))
        {
            RunScript.execute(connection, reader);
            try (Statement statement = connection.createStatement())
            {
                try (var result = statement.executeQuery("SELECT config_value FROM DATABASE_CONFIG WHERE config_entry = 'SCHEMA_VERSION'"))
                {
                    if (!result.next() || result.getInt(1) < 1)
                    {
                        throw new SQLException("Backup has no valid schema version");
                    }
                }
                statement.executeQuery("SELECT COUNT(*) FROM JSON_STORE").close();
            }
        }
    }

    void restore() throws SQLException, IOException
    {
        validate(backup);
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Reader reader = Files.newBufferedReader(backup, StandardCharsets.UTF_8))
        {
            RunScript.execute(connection, reader);
        }
    }

    @Override public void close()
    {
        executor.shutdown();
        try
        {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) { executor.shutdownNow(); }
        }
        catch (InterruptedException e)
        {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
