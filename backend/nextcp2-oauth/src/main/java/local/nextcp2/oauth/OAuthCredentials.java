package local.nextcp2.oauth;

import org.springframework.beans.factory.annotation.Value;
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

@Service
class OAuthCredentials implements UserDetailsService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final PasswordEncoder verifier = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private volatile StoredCredentials current;

    OAuthCredentials(JdbcTemplate jdbc, @Value("${NEXTCP2_LOGIN_USERNAME:nextcp2}") String username,
            @Value("${NEXTCP2_LOGIN_PASSWORD}") String password,
            @Value("${NEXTCP2_OAUTH_CLIENT_SECRET}") String clientSecret) {
        this.jdbc = jdbc;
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
        current = stored.isEmpty() ? new StoredCredentials(username, encode(password), encode(clientSecret))
                : stored.getFirst();
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        StoredCredentials account = current;
        if (!account.username().equals(username)) {
            throw new UsernameNotFoundException("Unknown OAuth user");
        }
        return User.withUsername(account.username()).password(account.passwordHash()).roles("NEXTCP2").build();
    }

    String username() {
        return current.username();
    }

    String clientSecretHash() {
        return current.clientSecretHash();
    }

    void update(Change change) {
        StoredCredentials previous = current;
        if (change.currentPassword() == null || change.currentPassword().isEmpty()
                || change.currentPassword().length() > 1024
                || !verifier.matches(change.currentPassword(), previous.passwordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        String username = optionalValue(change.username());
        String password = optionalValue(change.password());
        String clientSecret = optionalValue(change.clientSecret());
        if (username == null && password == null && clientSecret == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if ((username != null && (username.length() > 128 || username.codePoints().anyMatch(Character::isISOControl)))
                || (password != null && password.length() > 1024)
                || (clientSecret != null && clientSecret.length() > 1024)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var updated = new StoredCredentials(username == null ? previous.username() : username.strip(),
                password == null ? previous.passwordHash() : encode(password),
                clientSecret == null ? previous.clientSecretHash() : encode(clientSecret));

        synchronized (this) {
            if (previous != current) {
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
            jdbc.update("""
                    MERGE INTO oauth_managed_credentials (id, username, password_hash, client_secret_hash)
                    KEY (id) VALUES (1, ?, ?, ?)
                    """, updated.username(), updated.passwordHash(), updated.clientSecretHash());
            current = updated;
        }
    }

    private String encode(String secret) {
        return "{pbkdf2@SpringSecurity_v5_8}" + encoder.encode(secret);
    }

    private static String optionalValue(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    record Change(String currentPassword, String username, String password, String clientSecret) {
    }

    private record StoredCredentials(String username, String passwordHash, String clientSecretHash) {
    }
}
