package nextcp.oauth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import org.h2.jdbcx.JdbcDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import nextcp.config.FileConfigPersistence;
import nextcp.dto.McpOAuthSettingsRequest;

@Service
@Lazy
class OAuthCredentials implements UserDetailsService {
    private final FileConfigPersistence persistence;
    private final Path dataDirectory;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final PasswordEncoder verifier = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private volatile StoredCredentials current;

    OAuthCredentials(FileConfigPersistence persistence, @Value("${NEXTCP2_OAUTH_DATA_DIR:}") String directory,
            @Value("${NEXTCP2_DB_PASSWORD:}") String databasePassword,
            @Value("${NEXTCP2_LOGIN_USERNAME:nextcp2}") String username,
            @Value("${NEXTCP2_LOGIN_PASSWORD:}") String password,
            @Value("${NEXTCP2_OAUTH_CLIENT_SECRET:}") String clientSecret) throws IOException {
        this.persistence = persistence;
        this.dataDirectory = (directory.isBlank() ? persistence.getDataDirectory().resolve("oauth") :
                Path.of(directory)).toAbsolutePath();
        Files.createDirectories(dataDirectory);
        if (directory.isBlank() && Files.getFileStore(dataDirectory).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(dataDirectory, PosixFilePermissions.fromString("rwx------"));
        }
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:file:" + dataDirectory.resolve("oauth"));
        dataSource.setUser("nextcp2");
        dataSource.setPassword(databasePassword);
        this.jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS oauth_managed_credentials (
                    id INTEGER PRIMARY KEY,
                    username VARCHAR(128) NOT NULL,
                    password_hash VARCHAR(256) NOT NULL,
                    client_secret_hash VARCHAR(256) NOT NULL
                )
                """);
        var stored = jdbc.query("""
                SELECT username, password_hash, client_secret_hash FROM oauth_managed_credentials WHERE id = 1
                """, (row, index) -> new StoredCredentials(row.getString(1), row.getString(2), row.getString(3)));
        if (!stored.isEmpty()) {
            current = stored.getFirst();
        } else if (!password.isBlank() && !clientSecret.isBlank()) {
            current = new StoredCredentials(username, encode(password), encode(clientSecret));
            store(current);
        }
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        StoredCredentials account = current;
        if (account == null || !account.username().equals(username)) {
            throw new UsernameNotFoundException("Unknown OAuth user");
        }
        return User.withUsername(account.username()).password(account.passwordHash()).roles("NEXTCP2").build();
    }

    Path dataDirectory() {
        return dataDirectory;
    }

    JdbcTemplate database() {
        return jdbc;
    }

    String username() {
        StoredCredentials account = current;
        return account == null ? "nextcp2" : account.username();
    }

    boolean configured() {
        return current != null;
    }

    String clientSecretHash() {
        StoredCredentials account = current;
        return account == null ? null : account.clientSecretHash();
    }

    synchronized void save(McpOAuthSettingsRequest change, OAuthSettings settings, boolean localRequest) throws IOException {
        StoredCredentials previous = current;
        if (previous == null && !localRequest) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (previous != null && (change.currentPassword == null || change.currentPassword.length() > 1024
                || !verifier.matches(change.currentPassword, previous.passwordHash()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        String username = optionalValue(change.oauthUsername);
        String password = optionalValue(change.password);
        String clientSecret = optionalValue(change.clientSecret);
        if ((username != null && (username.length() > 128 || username.codePoints().anyMatch(Character::isISOControl)))
                || (password != null && password.length() > 1024)
                || (clientSecret != null && clientSecret.length() > 1024)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        StoredCredentials updated = previous;
        if (previous == null) {
            if (password != null && clientSecret != null) {
                updated = new StoredCredentials(username == null ? "nextcp2" : username.strip(),
                        encode(password), encode(clientSecret));
            } else if (settings.enabled() || password != null || clientSecret != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a password and a client secret");
            }
        } else if (username != null || password != null || clientSecret != null) {
            updated = new StoredCredentials(username == null ? previous.username() : username.strip(),
                    password == null ? previous.passwordHash() : encode(password),
                    clientSecret == null ? previous.clientSecretHash() : encode(clientSecret));
        }

        var config = persistence.getConfig().mcpConfig;
        String oldIssuer = config.oauthIssuer;
        String oldResource = config.oauthResource;
        String oldCallback = config.oauthCallback;
        boolean settingsChanged = !settings.issuer().equals(oldIssuer) || !settings.resource().equals(oldResource)
                || !settings.callback().equals(oldCallback);
        if (settingsChanged) {
            persistence.writeOAuthSettings(settings.issuer(), settings.resource(), settings.callback());
        }
        try {
            if (updated != null && !updated.equals(previous)) {
                store(updated);
                current = updated;
            }
        } catch (RuntimeException e) {
            if (settingsChanged) {
                try {
                    persistence.writeOAuthSettings(oldIssuer, oldResource, oldCallback);
                } catch (IOException rollback) {
                    e.addSuppressed(rollback);
                }
            }
            throw e;
        }
    }

    private void store(StoredCredentials credentials) {
        jdbc.update("""
                MERGE INTO oauth_managed_credentials (id, username, password_hash, client_secret_hash)
                KEY (id) VALUES (1, ?, ?, ?)
                """, credentials.username(), credentials.passwordHash(), credentials.clientSecretHash());
    }

    private String encode(String secret) {
        return "{pbkdf2@SpringSecurity_v5_8}" + encoder.encode(secret);
    }

    private static String optionalValue(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private record StoredCredentials(String username, String passwordHash, String clientSecretHash) {
    }
}
