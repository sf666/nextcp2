package local.nextcp2.oauth;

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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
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
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.util.UriUtils;

@SpringBootApplication
public class Nextcp2OAuth {
    private static final String CREDENTIALS_PATH = "/admin/credentials";
    private static final String MCP_SCOPE = "nextcp2.read";
    private static final String OFFLINE_SCOPE = "offline_access";

    public static void main(String[] args) {
        SpringApplication.run(Nextcp2OAuth.class, args);
    }

    @Bean
    @Order(1)
    SecurityFilterChain authorizationEndpoints(HttpSecurity http,
            @Value("${nextcp2.issuer}") String issuer, @Value("${nextcp2.resource}") String resource,
            @Value("${nextcp2.callback}") String callback) throws Exception {
        http.oauth2AuthorizationServer(server -> {
            http.securityMatcher(server.getEndpointsMatcher());
            server.authorizationServerMetadataEndpoint(metadata -> metadata.authorizationServerMetadataCustomizer(
                    builder -> builder.scope(MCP_SCOPE).scope(OFFLINE_SCOPE)
                            .claim("authorization_response_iss_parameter_supported", true)));
        });
        http.addFilterAfter(new ResourceAndIssuerFilter(resource, issuer, callback),
                SecurityContextHolderFilter.class);
        http.authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint("/login"),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain credentialManagement(HttpSecurity http,
            @Value("${NEXTCP2_OAUTH_UI_ORIGIN:}") String uiOrigin) throws Exception {
        var cors = new CorsConfiguration();
        if (!uiOrigin.isBlank()) {
            cors.setAllowedOrigins(List.of(uiOrigin.strip()));
        }
        cors.setAllowedMethods(List.of("GET", "POST"));
        cors.setAllowedHeaders(List.of("Content-Type"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(CREDENTIALS_PATH, cors);
        http.securityMatcher(CREDENTIALS_PATH)
                .cors(customizer -> customizer.configurationSource(source))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Every JSON write authenticates with the current password and ignores session cookies.
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(requests -> requests.requestMatchers(HttpMethod.GET, CREDENTIALS_PATH).permitAll()
                        .requestMatchers(HttpMethod.POST, CREDENTIALS_PATH).permitAll().anyRequest().denyAll());
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain login(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(requests -> requests.requestMatchers("/login", "/error").permitAll()
                .anyRequest().denyAll()).formLogin(Customizer.withDefaults());
        return http.build();
    }

    @Bean
    RegisteredClientRepository oauthClients(@Value("${nextcp2.callback}") String callback,
            OAuthCredentials credentials) {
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
                return secretHash.equals(stored.getClientSecret()) ? stored
                        : RegisteredClient.from(stored).clientSecret(secretHash).build();
            }
        };
    }

    @Bean
    AuthorizationServerSettings issuer(@Value("${nextcp2.issuer}") String url) {
        return AuthorizationServerSettings.builder().issuer(url).build();
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> audience(@Value("${nextcp2.resource}") String resource) {
        return context -> {
            if (OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                context.getClaims().audience(new ArrayList<>(List.of(resource)));
            }
        };
    }

    @Bean
    OAuth2AuthorizationService grants(JdbcTemplate jdbc, RegisteredClientRepository clients) {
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
    JWKSource<SecurityContext> signingKeys(@Value("${nextcp2.signing-key}") Path path) throws Exception {
        if (Files.notExists(path)) {
            RSAKey key = new RSAKeyGenerator(3072).keyID(UUID.randomUUID().toString()).generate();
            Path temporary = Files.createTempFile(path.getParent(), "signing-", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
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
