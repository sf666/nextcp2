package nextcp.db;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.api.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import nextcp.db.sql.DatabaseMapper;

/** Creates database sessions and maintains the on-disk database. */
@Service
public class SessionManager implements DisposableBean
{
    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);
    private static final int TARGET_DB_SCHEMA = 2;
    private final String filename;
    private final PooledDataSource dataSource;
    private final Environment environment;
    private SqlSessionFactory sqlSessionFactory;
    private DatabaseBackup backup;

    @Autowired
    public SessionManager(DatabaseConfig config)
    {
        if (StringUtils.isBlank(config.databaseFilename))
        {
            throw new IllegalArgumentException("Configuration 'databaseFilename' must be provided.");
        }
        filename = config.databaseFilename;
        log.info("Using database path: {}", filename);
        dataSource = new PooledDataSource("org.h2.Driver", "jdbc:h2:" + filename, "sa", "");
        environment = new Environment("development", new JdbcTransactionFactory(), dataSource);
        getSessionFactory(List.of(DatabaseMapper.class));
        boolean fileDatabase = !filename.startsWith("mem:") && !filename.startsWith("tcp:") && !filename.startsWith("ssl:");
        if (fileDatabase && !filename.contains(";"))
        {
            backup = new DatabaseBackup(filename);
        }
        boolean recovered = false;
        try
        {
            updateDatabaseToCurrentSchema();
        }
        catch (RuntimeException e)
        {
            if (backup == null || !isCorruption(e)) { throw e; }
            recover(e);
            recovered = true;
        }
        if (backup != null) { backup.start(recovered); }
    }

    public SqlSessionFactory getSessionFactory() { return sqlSessionFactory; }

    public SqlSessionFactory getSessionFactory(List<Class<?>> mapperList)
    {
        Configuration configuration = new Configuration(environment);
        for (Class<?> mapper : mapperList) { configuration.addMapper(mapper); }
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(configuration);
        return sqlSessionFactory;
    }

    public void updateDatabaseToCurrentSchema()
    {
        int currentVersion = getCurrentSchemaVersion();
        if (currentVersion > TARGET_DB_SCHEMA)
        {
            throw new IllegalStateException("Database schema is newer than this application: " + currentVersion);
        }
        while (currentVersion < TARGET_DB_SCHEMA) { runScript(String.format("/sql/%d.sql", ++currentVersion)); }
        try (SqlSession session = sqlSessionFactory.openSession();
             Statement statement = session.getConnection().createStatement())
        {
            statement.executeQuery("SELECT COUNT(*) FROM JSON_STORE").close();
        }
        catch (SQLException e) { throw new IllegalStateException("Cannot verify database schema", e); }
    }

    private void runScript(String path)
    {
        try (InputStream resource = SessionManager.class.getResourceAsStream(path);
             InputStreamReader reader = new InputStreamReader(resource, StandardCharsets.UTF_8);
             SqlSession session = sqlSessionFactory.openSession())
        {
            org.apache.ibatis.jdbc.ScriptRunner runner = new org.apache.ibatis.jdbc.ScriptRunner(session.getConnection());
            runner.setStopOnError(true);
            runner.runScript(reader);
            session.commit();
        }
        catch (Exception e) { throw new IllegalStateException("Cannot update database using " + path, e); }
    }

    public int getCurrentSchemaVersion()
    {
        try (SqlSession session = sqlSessionFactory.openSession())
        {
            Integer count = session.selectOne("nextcp.db.sql.DatabaseMapper.findTableName", "DATABASE_CONFIG");
            if (count == 0) { return 0; }
            Integer version = session.selectOne("nextcp.db.sql.DatabaseMapper.selectSchemaVersion");
            if (version == null) { throw new IllegalStateException("Database schema version is missing"); }
            return version;
        }
    }

    private static boolean isCorruption(Throwable failure)
    {
        boolean ioError = false;
        boolean truncated = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
        {
            if (cause instanceof SQLException sql && sql.getErrorCode() == ErrorCode.FILE_CORRUPTED_1) { return true; }
            if (cause instanceof SQLException sql && sql.getErrorCode() == ErrorCode.IO_EXCEPTION_1) { ioError = true; }
            if (cause instanceof EOFException) { truncated = true; }
        }
        return ioError && truncated;
    }

    private void recover(Exception failure)
    {
        log.error("Database corruption detected; preserving the database and attempting recovery", failure);
        dataSource.forceCloseAll();
        Path database = Path.of(filename + ".mv.db");
        try
        {
            if (!Files.isRegularFile(database)) { throw new IllegalStateException("Corrupt database file not found: " + database); }
            Path preserved = database.resolveSibling(database.getFileName() + ".corrupt-" + Instant.now().toEpochMilli());
            Files.move(database, preserved);
            log.error("Preserved corrupt database at {}", preserved);
            if (Files.isRegularFile(backup.backupPath()))
            {
                Path savedBackup = backup.backupPath().resolveSibling(backup.backupPath().getFileName()
                    + ".recovery-" + Instant.now().toEpochMilli());
                Files.copy(backup.backupPath(), savedBackup);
                log.warn("Preserved the pre-recovery backup at {}", savedBackup);
                try
                {
                    backup.restore();
                    updateDatabaseToCurrentSchema();
                    log.warn("Restored database from {}", backup.backupPath());
                    return;
                }
                catch (Exception restoreFailure)
                {
                    log.error("Database backup could not be restored; preserving the attempted restore", restoreFailure);
                    dataSource.forceCloseAll();
                    if (Files.exists(database))
                    {
                        Files.move(database, database.resolveSibling(database.getFileName() + ".failed-restore-" + Instant.now().toEpochMilli()));
                    }
                }
            }
            log.error("Creating an empty database; saved settings since the last usable backup are unavailable");
            updateDatabaseToCurrentSchema();
        }
        catch (Exception e) { throw new IllegalStateException("Database recovery failed; preserved files must be inspected", e); }
    }

    @Override public void destroy()
    {
        if (backup != null) { backup.close(); }
        dataSource.forceCloseAll();
    }
}
