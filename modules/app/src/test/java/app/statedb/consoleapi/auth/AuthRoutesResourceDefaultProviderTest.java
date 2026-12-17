package app.statedb.consoleapi.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Covers the unset {@code statedb.oidc.default-provider} branches without a second app boot. */
class AuthRoutesResourceDefaultProviderTest {

  @Test
  void unsetDefaultProviderFailsDirectLoginAndRedirectsCliLoginToChooser() {
    AuthRoutesResource resource = new AuthRoutesResource();
    resource.defaultProvider = Optional.empty();
    resource.identity = QuarkusSecurityIdentity.builder().setAnonymous(true).build();

    assertThrows(ServiceUnavailableException.class, () -> resource.login(null));

    Response cli = resource.cliLogin(null, null, "59123", "nonce-abc", "laptop", null);
    assertEquals(303, cli.getStatus());
    String location = cli.getHeaderString("Location");
    assertTrue(
        location.startsWith("/console/login?returnTo="),
        "expected redirect to console login screen, got " + location);
    assertTrue(location.contains("nonce-abc"), "expected nonce preserved in returnTo: " + location);
  }
}
