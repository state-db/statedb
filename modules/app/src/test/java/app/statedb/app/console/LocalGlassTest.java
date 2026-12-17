package app.statedb.app.console;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.consoleapi.auth.LocalGlass;
import io.vertx.core.net.SocketAddress;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Pure unit checks for break-glass origin and password/PBKDF2 verification. */
class LocalGlassTest {

  /** As produced by the bootstrap Lambda in {@code deploy/aws/cloudformation.yaml}. */
  private static final String PBKDF2_HASH =
      "$pbkdf2-sha256$600000$c3RhdGVkYi1maXh0dXJlMA==$p/OYbkEBUe4q5qlL9mh8CCCbJJ95ZRGFIiAJlE7qQFo=";

  @Test
  void loopbackOriginPolicy() {
    assertTrue(LocalGlass.isLoopback(SocketAddress.inetSocketAddress(8080, "127.0.0.1")));
    assertTrue(LocalGlass.isLoopback(SocketAddress.inetSocketAddress(8080, "::1")));
    assertFalse(LocalGlass.isLoopback(SocketAddress.inetSocketAddress(8080, "10.0.0.5")));
    assertFalse(LocalGlass.isLoopback(SocketAddress.inetSocketAddress(8080, "172.17.0.1")));
    assertFalse(LocalGlass.isLoopback(SocketAddress.inetSocketAddress(8080, "192.168.1.10")));
    assertFalse(LocalGlass.isLoopback(null));
    assertFalse(LocalGlass.isLoopback(SocketAddress.domainSocketAddress("/tmp/sock")));
  }

  @Test
  void unconfiguredBreakGlassIsInactiveAndRejectsPasswords() {
    LocalGlass unconfigured = LocalGlass.forConfig(Optional.empty(), false);
    assertFalse(unconfigured.passwordConfigured());
    assertFalse(unconfigured.active());
    assertFalse(unconfigured.verify("anything".toCharArray()));

    LocalGlass blank = LocalGlass.forConfig(Optional.of("   "), false);
    assertFalse(blank.passwordConfigured());
    assertFalse(blank.active());
    assertFalse(blank.verify("anything".toCharArray()));
  }

  @Test
  void pbkdf2HashVerifiesManagedInstallerPassword() {
    LocalGlass glass = LocalGlass.forConfig(Optional.of(PBKDF2_HASH), false);
    assertTrue(glass.passwordConfigured());
    assertTrue(glass.verify("glass-recovery-pw".toCharArray()));
    assertFalse(glass.verify("glass-recovery-pX".toCharArray()));
  }
}
