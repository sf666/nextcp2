package nextcp.db;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DatabaseRecoveryTest
{
    @TempDir Path directory;

    @Test
    void restoresSavedDataAfterCorruption() throws Exception
    {
        String filename = directory.resolve("settings").toString();
        SessionManager manager = new SessionManager(new DatabaseConfig(filename));
        try (var connection = DriverManager.getConnection("jdbc:h2:" + filename, "sa", "");
             var statement = connection.createStatement())
        {
            statement.execute("INSERT INTO JSON_STORE VALUES ('SERVER_DEVICES', 'saved servers')");
        }
        manager.destroy();
        try (DatabaseBackup backup = new DatabaseBackup(filename)) { backup.backupSafely(); }
        assertTrue(Files.exists(Path.of(filename + ".backup.sql")));
        Files.writeString(Path.of(filename + ".mv.db"), "not an H2 database");
        SessionManager recovered = new SessionManager(new DatabaseConfig(filename));
        try (var session = recovered.getSessionFactory().openSession())
        {
            assertEquals("saved servers", session.selectOne("nextcp.db.sql.DatabaseMapper.selectJsonValue", "SERVER_DEVICES"));
        }
        finally { recovered.destroy(); }
        try (var files = Files.list(directory))
        {
            assertTrue(files.anyMatch(path -> path.getFileName().toString().contains(".corrupt-")));
        }
    }

    @Test
    void createsEmptyDatabaseWhenNoBackupExists() throws Exception
    {
        String filename = directory.resolve("settings").toString();
        SessionManager manager = new SessionManager(new DatabaseConfig(filename));
        manager.destroy();
        Files.deleteIfExists(Path.of(filename + ".backup.sql"));
        Files.writeString(Path.of(filename + ".mv.db"), "not an H2 database");
        SessionManager recovered = new SessionManager(new DatabaseConfig(filename));
        try { assertEquals(2, recovered.getCurrentSchemaVersion()); }
        finally { recovered.destroy(); }
    }

    @Test
    void invalidBackupDoesNotReplaceLastGoodBackup() throws Exception
    {
        String filename = directory.resolve("settings").toString();
        SessionManager manager = new SessionManager(new DatabaseConfig(filename));
        manager.destroy();
        try (DatabaseBackup backup = new DatabaseBackup(filename))
        {
            backup.backupSafely();
            byte[] good = Files.readAllBytes(backup.backupPath());
            Files.writeString(Path.of(filename + ".mv.db"), "broken");
            backup.backupSafely();
            assertArrayEquals(good, Files.readAllBytes(backup.backupPath()));
        }
    }

    @Test
    void invalidRestoreFallsBackToEmptyDatabaseAndPreservesBothFiles() throws Exception
    {
        String filename = directory.resolve("settings").toString();
        SessionManager manager = new SessionManager(new DatabaseConfig(filename));
        manager.destroy();
        Path backup = Path.of(filename + ".backup.sql");
        Files.writeString(backup, "invalid SQL");
        Files.writeString(Path.of(filename + ".mv.db"), "not an H2 database");
        SessionManager recovered = new SessionManager(new DatabaseConfig(filename));
        try { assertEquals(2, recovered.getCurrentSchemaVersion()); }
        finally { recovered.destroy(); }
        assertEquals("invalid SQL", Files.readString(backup));
        try (var files = Files.list(directory))
        {
            assertTrue(files.anyMatch(path -> path.getFileName().toString().contains(".corrupt-")));
        }
    }
}
