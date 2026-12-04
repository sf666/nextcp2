package nextcp.oauth;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import nextcp.config.FileConfigPersistence;
import nextcp.dto.McpOAuthSettingsRequest;
import nextcp.dto.McpServerInfoDto;

@RestController
@RequestMapping("/ConfigurationService/mcpServer")
class McpSettingsController {
    private final FileConfigPersistence persistence;
    private final OAuthCredentials credentials;
    private final OAuthSettings active;
    private final OAuthSettings defaults;
    private final boolean mcpEnabled;
    private final String endpoint;

    McpSettingsController(FileConfigPersistence persistence, @Lazy OAuthCredentials credentials,
            Environment environment, @Value("${spring.ai.mcp.server.enabled:true}") boolean mcpEnabled,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        this.persistence = persistence;
        this.credentials = credentials;
        this.active = OAuthSettings.active(environment);
        this.defaults = OAuthSettings.configured(environment);
        this.mcpEnabled = mcpEnabled;
        this.endpoint = endpoint;
    }

    @GetMapping
    ResponseEntity<McpServerInfoDto> configuration() {
        var mcpConfig = persistence.getConfig().mcpConfig;
        OAuthSettings saved = OAuthSettings.saved(mcpConfig, defaults);
        boolean restartRequired = mcpConfig.oauthIssuer != null && !active.equals(saved);
        var info = new McpServerInfoDto(mcpEnabled, endpoint, active.enabled(), restartRequired,
                saved.issuer(), saved.resource(), saved.callback(), credentials.username(), credentials.configured());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(info);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<McpServerInfoDto> save(@RequestBody McpOAuthSettingsRequest change, HttpServletRequest request)
            throws IOException {
        OAuthSettings settings = OAuthSettings.validated(change.oauthIssuer, change.oauthResource, change.oauthCallback);
        credentials.save(change, settings, isLocal(request.getRemoteAddr()));
        return configuration();
    }

    private static boolean isLocal(String remoteAddress) {
        try {
            InetAddress address = InetAddress.getByName(remoteAddress);
            return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || (address instanceof Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc);
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
