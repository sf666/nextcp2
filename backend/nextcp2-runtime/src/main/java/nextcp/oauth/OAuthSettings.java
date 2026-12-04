package nextcp.oauth;

import java.net.URI;
import java.util.Map;
import java.util.Set;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import nextcp.dto.McpConfig;

public record OAuthSettings(String issuer, String resource, String callback) {
    public static final String PATH = "/nextcp2-oauth";
    public static final String DEFAULT_CALLBACK = "https://chatgpt.com/connector_platform_oauth_redirect";
    private static final String ISSUER = "nextcp2.oauth.issuer";
    private static final String RESOURCE = "nextcp2.oauth.resource";
    private static final String CALLBACK = "nextcp2.oauth.callback";
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    public static Map<String, Object> startupProperties(McpConfig config) {
        if (config == null || config.oauthIssuer == null) {
            return Map.of();
        }
        return Map.of(ISSUER, config.oauthIssuer, RESOURCE, value(config.oauthResource),
                CALLBACK, withDefaultCallback(config.oauthCallback));
    }

    static OAuthSettings active(Environment environment) {
        // Earlier installations could set the public addresses solely for display in the UI.
        if (!environment.containsProperty(ISSUER) && !environment.containsProperty("NEXTCP2_DB_PASSWORD")) {
            return new OAuthSettings("", "", DEFAULT_CALLBACK);
        }
        return configured(environment);
    }

    static OAuthSettings configured(Environment environment) {
        return new OAuthSettings(
                environment.getProperty(ISSUER, environment.getProperty("NEXTCP2_OAUTH_ISSUER", "")),
                environment.getProperty(RESOURCE, environment.getProperty("NEXTCP2_OAUTH_RESOURCE", "")),
                environment.getProperty(CALLBACK, environment.getProperty("NEXTCP2_OAUTH_CALLBACK", DEFAULT_CALLBACK)));
    }

    static OAuthSettings saved(McpConfig config, OAuthSettings startup) {
        return config.oauthIssuer == null ? startup : new OAuthSettings(config.oauthIssuer,
                value(config.oauthResource), withDefaultCallback(config.oauthCallback));
    }

    static OAuthSettings validated(String issuer, String resource, String callback) {
        var settings = new OAuthSettings(value(issuer).strip(), value(resource).strip(), withDefaultCallback(callback));
        if (!settings.issuer().isEmpty()) {
            URI issuerUrl = requireUrl(settings.issuer());
            if (!issuerUrl.getPath().endsWith(PATH) || issuerUrl.getQuery() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The OAuth issuer must end in " + PATH);
            }
            requireUrl(settings.resource());
        } else if (!settings.resource().isEmpty()) {
            requireUrl(settings.resource());
        }
        requireUrl(settings.callback());
        return settings;
    }

    boolean enabled() {
        return !issuer.isBlank();
    }

    private static URI requireUrl(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (host != null && uri.getUserInfo() == null && uri.getFragment() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                        || ("http".equalsIgnoreCase(uri.getScheme()) && LOOPBACK.contains(host)))) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // Return the same validation error for malformed URLs and unsupported schemes.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid HTTPS URL");
    }

    private static String withDefaultCallback(String callback) {
        return callback == null || callback.isBlank() ? DEFAULT_CALLBACK : callback.strip();
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}
