package local.nextcp2.oauth;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(path = "/admin/credentials", produces = MediaType.APPLICATION_JSON_VALUE)
class OAuthCredentialsController {
    private static final Set<String> LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private final OAuthCredentials credentials;

    OAuthCredentialsController(OAuthCredentials credentials) {
        this.credentials = credentials;
    }

    @GetMapping
    ResponseEntity<Account> getAccount(HttpServletRequest request) {
        requireSecureTransport(request);
        return account();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Account> save(@RequestBody OAuthCredentials.Change change, HttpServletRequest request) {
        requireSecureTransport(request);
        credentials.update(change);
        return account();
    }

    private ResponseEntity<Account> account() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Account(credentials.username()));
    }

    private static void requireSecureTransport(HttpServletRequest request) {
        if (!request.isSecure() && !(LOOPBACK_HOSTS.contains(request.getServerName())
                && LOOPBACK_ADDRESSES.contains(request.getRemoteAddr()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    record Account(String username) {
    }
}
