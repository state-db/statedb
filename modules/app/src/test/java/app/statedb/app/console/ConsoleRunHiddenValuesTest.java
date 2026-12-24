package app.statedb.app.console;

import static app.statedb.app.console.OidcConsoleSessionFixture.loginAs;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.events.UpdateEvent;
import app.statedb.persistence.events.UpdateEventView;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.http.Cookie;
import io.restassured.path.json.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The console's event feed and stack outputs, which carry a run's values next to its diffs. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
class ConsoleRunHiddenValuesTest extends DatabaseTest {

  private static final String ORG = "run-hidden-org";
  private static final String PROJECT = "shop";
  private static final String STACK = "dev";
  private static final String BASE = "/api/pulumi/stacks/" + ORG + "/" + PROJECT + "/" + STACK;
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void theEventFeedMasksHiddenPathsAndSecretWrappers() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resourcePreEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "old": {
                "inputs": {"config": {"host": "db.old", "token": "old-token-value"}},
                "outputs": {"config": {"host": "db.old", "token": "old-token-value"}},
                "hideDiffs": ["config.token"]
              },
              "new": {
                "inputs": {"config": {"host": "db.new", "token": "new-token-value",
                    "users": [{"apiKey": "new-first-key"}, {"apiKey": "new-second-key"}]},
                  "password": {"4dabf18193072939515e22adb298388d": "d0e6a833031e9bbcd3f4e8bde6ca49a4",
                    "secret": true, "value": "wrapped-plaintext"}}
              },
              "detailedDiff": {"config": {"diffKind": "update", "inputDiff": true}}
            }}}
            """,
            """
            {"sequence": 2, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "new": {"inputs": {"config": {"host": "db.new", "token": "new-token-value",
                    "users": [{"apiKey": "late-first-key"}]}},
                "hideDiffs": ["config.token", "config.users[*].apiKey"]}
            }}}
            """);

    String body =
        given()
            .cookie(session.getName(), session.getValue())
            .get(BASE + "/updates/" + updateId + "/events")
            .then()
            .statusCode(200)
            .extract()
            .asString();

    for (String hidden :
        new String[] {
          "old-token-value",
          "new-token-value",
          "new-first-key",
          "new-second-key",
          "late-first-key",
          "wrapped-plaintext"
        }) {
      assertFalse(body.contains(hidden), hidden + " reached the feed: " + body);
    }
    JsonPath feed = JsonPath.from(body);
    assertEquals(List.of(1, 2), feed.getList("events.sequence"));
    assertEquals(List.of("resourcePre", "resOutputs"), feed.getList("events.kind"));
    String pre = "events[0].payload.resourcePreEvent.metadata.";
    assertEquals("db.new", feed.getString(pre + "new.inputs.config.host"));
    assertEquals("[secret]", feed.getString(pre + "old.inputs.config.token"));
    assertEquals("[secret]", feed.getString(pre + "new.inputs.password"));
    assertEquals("urn:pulumi:dev::shop::pkg:index:Thing::main", feed.getString(pre + "urn"));
  }

  @Test
  void theStackOutputsMaskHiddenPathsAndSecretWrappers() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "old": {"outputs": {"config": {"host": "db.old", "token": "old-token-value"},
                "apiKey": "old-api-key", "endpoint": "https://old.example"}},
              "new": {"outputs": {"config": {"host": "db.new", "token": "new-token-value"},
                  "apiKey": "new-api-key", "endpoint": "https://new.example"},
                "hideDiffs": ["config.token", "apiKey"]}
            }}}
            """);

    String body =
        given()
            .cookie(session.getName(), session.getValue())
            .get(BASE + "/previews/" + updateId)
            .then()
            .statusCode(200)
            .extract()
            .asString();

    for (String hidden :
        new String[] {"old-token-value", "new-token-value", "old-api-key", "new-api-key"}) {
      assertFalse(body.contains(hidden), hidden + " reached the outputs: " + body);
    }
    JsonPath run = JsonPath.from(body);
    String config = "changes.outputs.find { it.key == 'config' }.";
    assertEquals("db.new", run.getString(config + "newValue.host"));
    assertEquals("[secret]", run.getString(config + "oldValue.token"));
    assertEquals("[secret]", run.getString(config + "newValue.token"));
    String apiKey = "changes.outputs.find { it.key == 'apiKey' }.";
    assertEquals("[secret]", run.getString(apiKey + "newValue"));
    assertEquals(
        "https://new.example",
        run.getString("changes.outputs.find { it.key == 'endpoint' }.newValue"));
  }

  @Test
  void aHiddenChildInsideAnOutputValueWrapperIsMaskedInTheFeedAndTheOutputs() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "new": {"outputs": {"config": {"4dabf18193072939515e22adb298388d":
                    "d0e6a833031e9bbcd3f4e8bde6ca49a4",
                  "value": {"host": "db.new", "token": "wrapped-token-value"}}},
                "hideDiffs": ["config.token"]}
            }}}
            """);

    String feed = get(session, BASE + "/updates/" + updateId + "/events");
    String outputs = get(session, BASE + "/previews/" + updateId);

    assertFalse(feed.contains("wrapped-token-value"), feed);
    assertFalse(outputs.contains("wrapped-token-value"), outputs);
    assertTrue(feed.contains("db.new"), feed);
  }

  @Test
  void anOutputKeyWithABackslashIsMaskedByItsOwnHiddenPath() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "new": {"outputs": {"db\\\\config": "backslash-key-value", "endpoint": "kept"},
                "hideDiffs": ["db\\\\config"]}
            }}}
            """);

    String outputs = get(session, BASE + "/previews/" + updateId);

    assertFalse(outputs.contains("backslash-key-value"), outputs);
    assertTrue(outputs.contains("kept"), outputs);
  }

  @Test
  void aHiddenPathDoesNotMaskValuesWhoseContainerKindDiffers() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "old": {"inputs": {"users": ["old-user"], "tags": {"env": "old-env"}}},
              "new": {"inputs": {"users": {"first": "kept-first", "second": "kept-second"},
                  "tags": ["kept-tag"]},
                "hideDiffs": ["users[0]", "tags.env"]}
            }}}
            """);

    String feed = get(session, BASE + "/updates/" + updateId + "/events");

    assertFalse(feed.contains("old-user"), feed);
    assertFalse(feed.contains("old-env"), feed);
    for (String kept : new String[] {"kept-first", "kept-second", "kept-tag"}) {
      assertTrue(feed.contains(kept), kept + " was masked: " + feed);
    }
  }

  @Test
  void aLaterFeedPageIsMaskedByPathsAnEarlierEventDeclared() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resourcePreEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "new": {"inputs": {"config": {"token": "declared-token"}},
                "hideDiffs": ["config.token"]}
            }}}
            """,
            """
            {"sequence": 2, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "new": {"outputs": {"config": {"host": "db.new", "token": "later-token"}}}
            }}}
            """);

    String feed = get(session, BASE + "/updates/" + updateId + "/events?after=1");

    assertFalse(feed.contains("later-token"), feed);
    assertTrue(feed.contains("db.new"), feed);
  }

  @Test
  void anOutputKeyNamedAsAWildcardIsNotMaskedByUnrelatedHiddenPaths() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "new": {"outputs": {"*": "star-output-value", "apiKey": "api-key-value"},
                "hideDiffs": ["apiKey"]}
            }}}
            """);

    String outputs = get(session, BASE + "/previews/" + updateId);

    assertFalse(outputs.contains("api-key-value"), outputs);
    assertTrue(outputs.contains("star-output-value"), outputs);
  }

  @Test
  void aDiffPathInsideASecretWrapperNeverShowsTheWrappedValue() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    String secret =
        "{\"4dabf18193072939515e22adb298388d\": \"1b47061264138c4ac30d75fd1eb44270\", \"value\": \"%s\"}";
    String flagged =
        "{\"4dabf18193072939515e22adb298388d\": \"d0e6a833031e9bbcd3f4e8bde6ca49a4\", \"secret\": true, \"value\": \"%s\"}";
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resourcePreEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "old": {"inputs": {"config": %s, "outer": {"inner": %s},
                  "list": [%s], "flagged": %s}},
              "new": {"inputs": {"config": %s, "outer": {"inner": %s},
                  "list": [%s], "flagged": %s}},
              "detailedDiff": {
                "config.value": {"diffKind": "update", "inputDiff": true},
                "outer.inner.value": {"diffKind": "update", "inputDiff": true},
                "list[0].value": {"diffKind": "update", "inputDiff": true},
                "flagged.value": {"diffKind": "update", "inputDiff": true}}
            }}}
            """
                .formatted(
                    secret.formatted("old-config-plain"),
                    secret.formatted("old-inner-plain"),
                    secret.formatted("old-list-plain"),
                    flagged.formatted("old-flagged-plain"),
                    secret.formatted("new-config-plain"),
                    secret.formatted("new-inner-plain"),
                    secret.formatted("new-list-plain"),
                    flagged.formatted("new-flagged-plain")));

    String body = get(session, BASE + "/previews/" + updateId);

    for (String plain :
        new String[] {
          "old-config-plain",
          "new-config-plain",
          "old-inner-plain",
          "new-inner-plain",
          "old-list-plain",
          "new-list-plain",
          "old-flagged-plain",
          "new-flagged-plain"
        }) {
      assertFalse(body.contains(plain), plain + " reached the properties: " + body);
    }
    JsonPath run = JsonPath.from(body);
    for (String path :
        new String[] {"config.value", "outer.inner.value", "list[0].value", "flagged.value"}) {
      String property = "changes.changed[0].properties.find { it.path == '" + path + "' }.";
      assertTrue(run.getBoolean(property + "secret"), path);
      assertTrue(run.getBoolean(property + "oldPresent"), path);
      assertTrue(run.getBoolean(property + "newPresent"), path);
      assertEquals("[secret]", run.getString(property + "oldValue"), path);
      assertEquals("[secret]", run.getString(property + "newValue"), path);
    }
  }

  @Test
  void aSecretWrapperWhereTheStackOutputsBelongShowsNoOutputs() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "new": {"outputs": {"4dabf18193072939515e22adb298388d":
                    "1b47061264138c4ac30d75fd1eb44270", "value": "root-wrapper-plain"}}
            }}}
            """);

    String body = get(session, BASE + "/previews/" + updateId);

    assertFalse(body.contains("root-wrapper-plain"), body);
  }

  @Test
  void aSecretOutputMapOnOneSideReportsNoOutputChanges() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pulumi:pulumi:Stack::shop-dev",
              "type": "pulumi:pulumi:Stack",
              "old": {"outputs": {"endpoint": "https://old.example"}},
              "new": {"outputs": {"4dabf18193072939515e22adb298388d":
                    "1b47061264138c4ac30d75fd1eb44270", "value": "root-wrapper-plain"}}
            }}}
            """);

    JsonPath run = JsonPath.from(get(session, BASE + "/previews/" + updateId));

    assertEquals(List.of(), run.getList("changes.outputs"));
  }

  @Test
  void aHiddenChildOfAPropertyThatChangesAsAWholeStaysOutOfTheRunResponse() throws Exception {
    UUID stackId = db.seedStack(ORG, PROJECT, STACK).stackId();
    Cookie session = loginAs(ORG, OrgMember.Role.owner);
    // A later step of the same resource declares the hidden path the first step does not.
    UUID updateId =
        seed(
            stackId,
            """
            {"sequence": 1, "timestamp": 0, "resourcePreEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "old": {
                "inputs": {"config": {"host": "db.old", "token": "old-token-value",
                  "users": [{"name": "a", "apiKey": "old-nested-key"},
                  {"name": "b", "apiKey": "old-second-key"}]}},
                "hideDiffs": ["config.token"]
              },
              "new": {
                "inputs": {"config": {"host": "db.new", "token": "new-token-value",
                  "users": [{"name": "a", "apiKey": "new-nested-key"},
                  {"name": "b", "apiKey": "new-second-key"}]}}
              },
              "detailedDiff": {"config": {"diffKind": "update", "inputDiff": true}}
            }}}
            """,
            """
            {"sequence": 2, "timestamp": 0, "resOutputsEvent": {"metadata": {
              "op": "update",
              "urn": "urn:pulumi:dev::shop::pkg:index:Thing::main",
              "type": "pkg:index:Thing",
              "new": {"inputs": {}, "hideDiffs": ["config.users[*].apiKey"]}
            }}}
            """);

    String body = get(session, BASE + "/previews/" + updateId);

    for (String hidden :
        new String[] {
          "old-token-value",
          "new-token-value",
          "old-nested-key",
          "new-nested-key",
          "old-second-key",
          "new-second-key"
        }) {
      assertFalse(body.contains(hidden), hidden + " reached the response: " + body);
    }
    JsonPath run = JsonPath.from(body);
    assertEquals("config", run.getString("changes.changed[0].properties[0].path"));
    assertEquals(
        "db.old",
        run.getString("changes.changed[0].properties[0].oldValue.host"),
        "the visible siblings of a hidden child stay");
    assertEquals("db.new", run.getString("changes.changed[0].properties[0].newValue.host"));
    assertEquals("[secret]", run.getString("changes.changed[0].properties[0].oldValue.token"));
    assertEquals("[secret]", run.getString("changes.changed[0].properties[0].newValue.token"));
    assertEquals(
        "[secret]", run.getString("changes.changed[0].properties[0].oldValue.users[0].apiKey"));
    assertEquals(
        "[secret]", run.getString("changes.changed[0].properties[0].newValue.users[0].apiKey"));
    assertEquals(
        "[secret]", run.getString("changes.changed[0].properties[0].newValue.users[1].apiKey"));
    assertTrue(run.getBoolean("changes.changed[0].properties[0].secret"));
  }

  private static String get(Cookie session, String path) {
    return given()
        .cookie(session.getName(), session.getValue())
        .get(path)
        .then()
        .statusCode(200)
        .extract()
        .asString();
  }

  private UUID seed(UUID stackId, String... events) throws Exception {
    JsonNode[] payloads = new JsonNode[events.length];
    for (int i = 0; i < events.length; i++) {
      payloads[i] = JSON.readTree(events[i]);
    }
    return requiringNew()
        .call(
            () -> {
              StackUpdate update = new StackUpdate();
              update.stackId = stackId;
              update.kind = StackUpdate.Kind.PREVIEW;
              update.status = StackUpdate.Status.SUCCEEDED;
              update.dryRun = true;
              update.version = 0;
              update.startedAt = Instant.parse("2026-01-01T00:00:00Z");
              update.endedAt = update.startedAt;
              update.persistAndFlush();
              for (JsonNode raw : payloads) {
                UpdateEventView view = new UpdateEventView(raw);
                UpdateEvent row = new UpdateEvent();
                row.stackId = stackId;
                row.updateId = update.id;
                row.sequence = view.sequence();
                row.kind = view.kind();
                row.severity = view.severity();
                row.payload = raw;
                row.persist();
              }
              return update.id;
            });
  }
}
