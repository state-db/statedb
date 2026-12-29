package app.statedb.vcs.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.vcs.VcsAppRegistry.AppCredentials;
import app.statedb.persistence.vcs.VcsConnection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GitHubAppTokenSourceTest {

  @Test
  void graphqlBotLoginUsesAppSlugWithoutRestSuffix() {
    var registrations =
        new app.statedb.persistence.vcs.VcsAppRegistry() {
          @Override
          public java.util.Optional<AppStatus> status(String host) {
            return java.util.Optional.of(
                new AppStatus(
                    "github.com",
                    12345,
                    "state-db",
                    "state-db",
                    "https://github.com/apps/state-db",
                    1));
          }
        };
    var source =
        new GitHubAppTokenSource(
            new ObjectMapper(), java.net.URI.create("https://api.github.com"), registrations);
    assertEquals("state-db", source.graphqlBotLogin());
  }

  @Test
  void keepsSiblingRepositoryTokensUntilTheConnectionOrAppChanges() throws Exception {
    Instant now = Instant.parse("2026-09-21T20:00:00Z");
    AtomicInteger mints = new AtomicInteger();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          byte[] response =
              ("{\"token\":\"token-"
                      + mints.incrementAndGet()
                      + "\",\"expires_at\":\""
                      + now.plusSeconds(3600)
                      + "\"}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(201, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
    try {
      var source =
          new GitHubAppTokenSource(
              HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
              new ObjectMapper(),
              URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
              null,
              Clock.fixed(now, ZoneOffset.UTC));
      String pem = pem(generateKeyPair());
      var app = new AppCredentials(12345, pem, 1, null, null, null);
      var upgradedApp = new AppCredentials(12345, pem, 2, null, null, null);
      var connection = new VcsConnection();
      connection.id = UUID.randomUUID();
      connection.installationId = 7L;

      assertEquals("token-1", source.token(connection, app, 1));
      assertEquals("token-2", source.token(connection, app, 2));
      assertEquals("token-3", source.token(connection, app, 0));
      assertEquals("token-1", source.token(connection, app, 1));
      assertEquals("token-2", source.token(connection, app, 2));
      assertEquals("token-3", source.token(connection, app, 0));

      // Returning to the earlier value mints again only if the change evicted its siblings.
      connection.version = 2;
      assertEquals("token-4", source.token(connection, app, 1));
      connection.version = 1;
      assertEquals("token-5", source.token(connection, app, 2));

      assertEquals("token-6", source.token(connection, upgradedApp, 1));
      assertEquals("token-7", source.token(connection, app, 2));

      connection.installationId = 8L;
      assertEquals("token-8", source.token(connection, app, 1));
      connection.installationId = 7L;
      assertEquals("token-9", source.token(connection, app, 2));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void signsShortLivedAppJwtWithConfiguredRsaKey() throws Exception {
    KeyPair keyPair = generateKeyPair();
    String pem = pem(keyPair);
    Instant now = Instant.parse("2026-09-21T20:00:00Z");
    ObjectMapper json = new ObjectMapper();
    String[] parts = GitHubAppJwt.sign(12345, pem, now).split("\\.");
    assertEquals(3, parts.length);
    JsonNode header = json.readTree(decode(parts[0]));
    JsonNode payload = json.readTree(decode(parts[1]));
    assertEquals("RS256", header.path("alg").asText());
    assertEquals("12345", payload.path("iss").asText());
    assertEquals(now.minusSeconds(60).getEpochSecond(), payload.path("iat").asLong());
    assertEquals(now.plusSeconds(540).getEpochSecond(), payload.path("exp").asLong());

    Signature verifier = Signature.getInstance("SHA256withRSA");
    verifier.initVerify(keyPair.getPublic());
    verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
    assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])));
  }

  private static KeyPair generateKeyPair() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    return generator.generateKeyPair();
  }

  private static String pem(KeyPair keyPair) {
    return "-----BEGIN PRIVATE KEY-----\n"
        + Base64.getMimeEncoder(64, new byte[] {'\n'})
            .encodeToString(keyPair.getPrivate().getEncoded())
        + "\n-----END PRIVATE KEY-----";
  }

  private static byte[] decode(String value) {
    return Base64.getUrlDecoder().decode(value);
  }
}
