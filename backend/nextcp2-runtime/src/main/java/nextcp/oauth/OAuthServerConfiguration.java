package nextcp.oauth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.web.util.UriUtils;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Conditional(OAuthServerConfiguration.Enabled.class)
class OAuthServerConfiguration {
    static final String LOGIN_PATH = OAuthSettings.PATH + "/login";
    static final String MCP_SCOPE = "nextcp2.read";
    static final String OFFLINE_SCOPE = "offline_access";

    static class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return OAuthSettings.active(context.getEnvironment()).enabled();
        }
    }

    @Bean
    DelegatingFilterProxyRegistrationBean oauthSecurityFilter() {
        var registration = new DelegatingFilterProxyRegistrationBean("springSecurityFilterChain");
        registration.addUrlPatterns(OAuthSettings.PATH + "/*");
        registration.setOrder(-100);
        return registration;
    }

    @Bean
    @Order(1)
    SecurityFilterChain authorizationEndpoints(HttpSecurity http, Environment environment) throws Exception {
        OAuthSettings settings = OAuthSettings.active(environment);
        var oauthPaths = PathPatternRequestMatcher.withDefaults().matcher(OAuthSettings.PATH + "/**");
        http.oauth2AuthorizationServer(server -> http.securityMatcher(
                new AndRequestMatcher(oauthPaths, server.getEndpointsMatcher())));
        http.addFilterAfter(new ResourceAndIssuerFilter(settings.resource(), settings.issuer(), settings.callback()),
                SecurityContextHolderFilter.class);
        http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint(LOGIN_PATH),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain login(HttpSecurity http) throws Exception {
        http.securityMatcher(LOGIN_PATH)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .formLogin(form -> form.loginPage(LOGIN_PATH).loginProcessingUrl(LOGIN_PATH)
                        .failureUrl(LOGIN_PATH + "?error"));
        return http.build();
    }

    @Bean
    RegisteredClientRepository oauthClients(Environment environment, OAuthCredentials credentials) {
        String callback = OAuthSettings.active(environment).callback();
        var client = RegisteredClient.withId("nextcp2-chatgpt").clientId("nextcp2-chatgpt")
                .clientSecret(credentials.clientSecretHash()).clientName("ChatGPT – nextcp2")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(callback).scope(MCP_SCOPE).scope(OFFLINE_SCOPE)
                .clientSettings(ClientSettings.builder().requireProofKey(true).build())
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(15))
                        .refreshTokenTimeToLive(Duration.ofDays(30)).reuseRefreshTokens(false).build())
                .build();
        var repository = new InMemoryRegisteredClientRepository(client);
        return new RegisteredClientRepository() {
            @Override
            public void save(RegisteredClient registeredClient) {
                repository.save(registeredClient);
            }

            @Override
            public RegisteredClient findById(String id) {
                return withCurrentSecret(repository.findById(id));
            }

            @Override
            public RegisteredClient findByClientId(String clientId) {
                return withCurrentSecret(repository.findByClientId(clientId));
            }

            private RegisteredClient withCurrentSecret(RegisteredClient stored) {
                if (stored == null) {
                    return null;
                }
                String secretHash = credentials.clientSecretHash();
                return Objects.equals(secretHash, stored.getClientSecret()) ? stored
                        : RegisteredClient.from(stored).clientSecret(secretHash).build();
            }
        };
    }

    @Bean
    AuthorizationServerSettings issuer(Environment environment) {
        String prefix = OAuthSettings.PATH;
        return AuthorizationServerSettings.builder().issuer(OAuthSettings.active(environment).issuer())
                .authorizationEndpoint(prefix + "/oauth2/authorize")
                .tokenEndpoint(prefix + "/oauth2/token")
                .jwkSetEndpoint(prefix + "/oauth2/jwks")
                .tokenRevocationEndpoint(prefix + "/oauth2/revoke")
                .tokenIntrospectionEndpoint(prefix + "/oauth2/introspect")
                .pushedAuthorizationRequestEndpoint(prefix + "/oauth2/par")
                .deviceAuthorizationEndpoint(prefix + "/oauth2/device_authorization")
                .deviceVerificationEndpoint(prefix + "/oauth2/device_verification")
                .build();
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> audience(Environment environment) {
        String resource = OAuthSettings.active(environment).resource();
        return context -> {
            if (OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                context.getClaims().audience(new ArrayList<>(List.of(resource)));
            }
        };
    }

    @Bean
    OAuth2AuthorizationService grants(OAuthCredentials credentials, RegisteredClientRepository clients) {
        JdbcTemplate jdbc = credentials.database();
        Integer installed = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_name = 'OAUTH2_AUTHORIZATION'",
                Integer.class);
        if (installed == 0) {
            new ResourceDatabasePopulator(new ClassPathResource(
                    "org/springframework/security/oauth2/server/authorization/oauth2-authorization-schema.sql"))
                    .execute(jdbc.getDataSource());
        }
        return new JdbcOAuth2AuthorizationService(jdbc, clients);
    }

    @Bean
    JWKSource<SecurityContext> signingKeys(OAuthCredentials credentials) throws Exception {
        Path path = credentials.dataDirectory().resolve("signing.jwk");
        if (Files.notExists(path)) {
            RSAKey key = new RSAKeyGenerator(3072).keyID(UUID.randomUUID().toString()).generate();
            Path temporary = Files.getFileStore(path.getParent()).supportsFileAttributeView("posix")
                    ? Files.createTempFile(path.getParent(), "signing-", ".tmp",
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                    : Files.createTempFile(path.getParent(), "signing-", ".tmp");
            try {
                Files.writeString(temporary, key.toJSONString(), StandardOpenOption.TRUNCATE_EXISTING);
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return new ImmutableJWKSet<>(new JWKSet(RSAKey.parse(Files.readString(path))));
    }

    private static final class ResourceAndIssuerFilter extends OncePerRequestFilter {
        private final String resource;
        private final String callbackPrefix;
        private final String issuerParameter;

        private ResourceAndIssuerFilter(String resource, String issuer, String callback) {
            this.resource = resource;
            this.callbackPrefix = callback + (callback.contains("?") ? "&" : "?");
            this.issuerParameter = "&iss=" + UriUtils.encodeQueryParam(issuer, StandardCharsets.UTF_8);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            String[] resources = request.getParameterValues("resource");
            if (resources != null && (resources.length != 1 || !resource.equals(resources[0]))) {
                response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"error\":\"invalid_target\"}");
                return;
            }
            chain.doFilter(request, new HttpServletResponseWrapper(response) {
                @Override
                public void sendRedirect(String location) throws IOException {
                    if (location.startsWith(callbackPrefix)) {
                        location += issuerParameter;
                    }
                    super.sendRedirect(location);
                }
            });
        }
    }
}
