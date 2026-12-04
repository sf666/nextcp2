package nextcp.oauth;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

@RestController
@Conditional(OAuthServerConfiguration.Enabled.class)
class OAuthHttpEndpoints {
    private final OAuthSettings settings;

    OAuthHttpEndpoints(Environment environment) {
        this.settings = OAuthSettings.active(environment);
    }

    @GetMapping({"/.well-known/oauth-authorization-server" + OAuthSettings.PATH,
            OAuthSettings.PATH + "/.well-known/oauth-authorization-server"})
    Map<String, Object> metadata() {
        String issuer = settings.issuer();
        return Map.ofEntries(
                Map.entry("issuer", issuer),
                Map.entry("authorization_endpoint", issuer + "/oauth2/authorize"),
                Map.entry("token_endpoint", issuer + "/oauth2/token"),
                Map.entry("jwks_uri", issuer + "/oauth2/jwks"),
                Map.entry("revocation_endpoint", issuer + "/oauth2/revoke"),
                Map.entry("introspection_endpoint", issuer + "/oauth2/introspect"),
                Map.entry("scopes_supported", List.of(OAuthServerConfiguration.MCP_SCOPE, OAuthServerConfiguration.OFFLINE_SCOPE)),
                Map.entry("response_types_supported", List.of("code")),
                Map.entry("grant_types_supported", List.of("authorization_code", "refresh_token")),
                Map.entry("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post")),
                Map.entry("code_challenge_methods_supported", List.of("S256")),
                Map.entry("authorization_response_iss_parameter_supported", true));
    }

    @GetMapping(path = OAuthServerConfiguration.LOGIN_PATH, produces = MediaType.TEXT_HTML_VALUE)
    String login(HttpServletRequest request, @RequestParam(name = "error", required = false) String error) {
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        return """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Sign in to nextCP/2</title></head>
                <body><main><h1>Sign in to nextCP/2</h1>
                %s
                <form method="post" action="%s">
                  <p><label>Username <input name="username" autocomplete="username" required autofocus></label></p>
                  <p><label>Password <input type="password" name="password" autocomplete="current-password" required></label></p>
                  <input type="hidden" name="%s" value="%s">
                  <button type="submit">Sign in</button>
                </form></main></body></html>
                """.formatted(error == null ? "" : "<p role=\"alert\">Incorrect username or password.</p>",
                HtmlUtils.htmlEscape(request.getContextPath() + OAuthServerConfiguration.LOGIN_PATH),
                HtmlUtils.htmlEscape(token.getParameterName()), HtmlUtils.htmlEscape(token.getToken()));
    }
}
