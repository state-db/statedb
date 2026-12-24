package app.statedb.app.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.report.SecretSentinel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class RunChangeDeriverTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final RunChangeDeriver deriver = new RunChangeDeriver();

  @Test
  void derivesAndRedactsTheOnePropertyModelUsedByBothSurfaces() throws Exception {
    String secret =
        "{\""
            + SecretSentinel.SIG_KEY
            + "\":\""
            + SecretSentinel.OUTPUT_VALUE
            + "\",\"secret\":true,\"value\":\"do-not-render\"}";
    JsonNode metadata =
        mapper.readTree(
            """
            {
              "op":"update",
              "urn":"urn:pulumi:dev::app::pkg:index:Thing::main",
              "type":"pkg:index:Thing",
              "old":{
                "inputs":{"plain":"old","__internal":"old"},
                "outputs":{"password":%s,"hidden":"old"},
                "hideDiffs":["hidden"]
              },
              "new":{
                "inputs":{"plain":"new","password":"replacement","hidden":"new"},
                "hideDiffs":["hidden"]
              },
              "detailedDiff":{
                "plain":{"diffKind":"update","inputDiff":true},
                "password":{"diffKind":"update","inputDiff":false},
                "hidden":{"diffKind":"update","inputDiff":false},
                "__internal":{"diffKind":"delete","inputDiff":true}
              }
            }
            """
                .formatted(secret));

    RunChanges changes = deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false);

    assertEquals(1, changes.changed().size());
    RunChanges.ResourceChange resource = changes.changed().getFirst();
    assertEquals("main", resource.name());
    assertEquals("update", resource.op());
    assertEquals(
        List.of("__internal", "password", "plain"),
        resource.properties().stream().map(RunChanges.PropertyChange::path).toList());
    assertTrue(property(resource, "__internal").internal());
    assertTrue(property(resource, "password").secret());
    assertEquals("\"[secret]\"", property(resource, "password").oldValue().toString());
    assertFalse(
        resource.properties().stream().anyMatch(property -> "hidden".equals(property.path())));
  }

  @Test
  void namesWhatForcesAReplacementAndMarksStatefulTypes() throws Exception {
    String urn = "urn:pulumi:dev::app::aws:rds/instance:Instance::db";
    JsonNode create =
        mapper.readTree(
            """
            {"op":"create-replacement","urn":"%s","type":"aws:rds/instance:Instance",
             "keys":["engine","__meta","secretKey"],
             "old":{"inputs":{},"hideDiffs":["secretKey"]},"new":{"inputs":{}},
             "detailedDiff":{
               "engine":{"diffKind":"update-replace","inputDiff":true},
               "storage.size":{"diffKind":"update-replace","inputDiff":true},
               "tags":{"diffKind":"update","inputDiff":true}}}
            """
                .formatted(urn));
    JsonNode delete =
        mapper.readTree(
            """
            {"op":"delete-replaced","urn":"%s","type":"aws:rds/instance:Instance",
             "old":{"inputs":{}}}
            """
                .formatted(urn));
    JsonNode update =
        mapper.readTree(
            """
            {"op":"update","urn":"urn:pulumi:dev::app::aws:sns/topic:Topic::t",
             "type":"aws:sns/topic:Topic","keys":["name"],
             "detailedDiff":{"name":{"diffKind":"update-replace","inputDiff":true}}}
            """);

    RunChanges changes =
        deriver.derive(
            List.of(
                event(1, "resourcePre", create),
                event(2, "resourcePre", delete),
                event(3, "resourcePre", update)),
            32,
            false);

    RunChanges.ResourceChange db = changes.changed().getFirst();
    assertEquals("replace", db.op());
    assertTrue(db.stateful());
    assertEquals(List.of("engine", "storage.size"), db.replaceReasons());
    RunChanges.ResourceChange topic = changes.changed().get(1);
    assertFalse(topic.stateful());
    assertEquals(List.of(), topic.replaceReasons(), "only a replacement has reasons");
  }

  @Test
  void aHiddenPathNamedOnAnyStepNeverReachesTheReplaceReasons() throws Exception {
    String urn = "urn:pulumi:dev::app::aws:rds/instance:Instance::db";
    JsonNode create =
        mapper.readTree(
            """
            {"op":"create-replacement","urn":"%s","type":"aws:rds/instance:Instance",
             "keys":["token","engine"],"old":{"inputs":{},"hideDiffs":["token"]},"new":{"inputs":{}}}
            """
                .formatted(urn));
    JsonNode delete =
        mapper.readTree(
            """
            {"op":"delete-replaced","urn":"%s","type":"aws:rds/instance:Instance",
             "old":{"inputs":{"engine":1}},
             "detailedDiff":{"engine":{"diffKind":"update-replace","inputDiff":true}}}
            """
                .formatted(urn));

    RunChanges changes =
        deriver.derive(
            List.of(event(1, "resourcePre", create), event(2, "resourcePre", delete)), 32, false);

    assertEquals(List.of("engine"), changes.changed().getFirst().replaceReasons());
  }

  @Test
  void aPathHiddenOnOneStepIsAbsentFromAnotherStepsDiff() throws Exception {
    String urn = "urn:pulumi:dev::app::aws:rds/instance:Instance::db";
    JsonNode create =
        mapper.readTree(
            """
            {"op":"create-replacement","urn":"%s","type":"aws:rds/instance:Instance",
             "old":{"inputs":{},"hideDiffs":["token"]},"new":{"inputs":{}}}
            """
                .formatted(urn));
    JsonNode delete =
        mapper.readTree(
            """
            {"op":"delete-replaced","urn":"%s","type":"aws:rds/instance:Instance",
             "old":{"inputs":{"engine":1,"token":"t"}},
             "detailedDiff":{"engine":{"diffKind":"update-replace","inputDiff":true},
                             "token":{"diffKind":"update-replace","inputDiff":true}}}
            """
                .formatted(urn));

    RunChanges.ResourceChange db =
        deriver
            .derive(
                List.of(event(1, "resourcePre", create), event(2, "resourcePre", delete)),
                32,
                false)
            .changed()
            .getFirst();

    assertEquals(List.of("engine"), db.replaceReasons());
    assertEquals(
        List.of("engine"), db.properties().stream().map(RunChanges.PropertyChange::path).toList());
  }

  @Test
  void aHiddenPathCoversTheOtherSpellingsOfItsDescendants() throws Exception {
    JsonNode metadata =
        mapper.readTree(
            """
            {"op":"replace","urn":"urn:pulumi:dev::app::pkg:index:Thing::t","type":"pkg:index:Thing",
             "old":{"inputs":{},"hideDiffs":["credentials.token","users[*].token"]},
             "detailedDiff":{
               "credentials[\\"token\\"]":{"diffKind":"update-replace","inputDiff":true},
               "users[0].token":{"diffKind":"update-replace","inputDiff":true},
               "users[0].name":{"diffKind":"update-replace","inputDiff":true}}}
            """);

    RunChanges.ResourceChange thing =
        deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false).changed().getFirst();

    assertEquals(List.of("users[0].name"), thing.replaceReasons());
    assertEquals(
        List.of("users[0].name"),
        thing.properties().stream().map(RunChanges.PropertyChange::path).toList());
  }

  @Test
  void aReplacementReasonSurvivesAStepWhoseDiffIsEmpty() throws Exception {
    String urn = "urn:pulumi:dev::app::aws:rds/instance:Instance::db";
    JsonNode create =
        mapper.readTree(
            """
            {"op":"create-replacement","urn":"%s","type":"aws:rds/instance:Instance",
             "detailedDiff":{"engine":{"diffKind":"update-replace","inputDiff":true}}}
            """
                .formatted(urn));
    JsonNode delete =
        mapper.readTree(
            """
            {"op":"delete-replaced","urn":"%s","type":"aws:rds/instance:Instance",
             "old":{"inputs":{"engine":1}},"detailedDiff":{}}
            """
                .formatted(urn));

    RunChanges.ResourceChange db =
        deriver
            .derive(
                List.of(event(1, "resourcePre", create), event(2, "resourcePre", delete)),
                32,
                false)
            .changed()
            .getFirst();

    assertEquals(List.of("engine"), db.replaceReasons());
  }

  @Test
  void aUrnOutsideTheKnownSchemesNamesItsLastSegment() throws Exception {
    JsonNode metadata =
        mapper.readTree(
            """
            {"op":"update","urn":"custom::db","type":"pkg:index:Thing"}
            """);

    RunChanges changes = deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false);

    assertEquals("db", changes.changed().getFirst().name());
  }

  @Test
  void aResourceNameKeepsEveryColonPairAfterTheTypeSegment() throws Exception {
    JsonNode tofu =
        mapper.readTree(
            """
            {"op":"update","type":"aws:aws_instance",
             "urn":"urn:tofu:prod::aws:aws_instance::aws_instance.node[\\"2001:db8::1\\"]"}
            """);
    JsonNode pulumi =
        mapper.readTree(
            """
            {"op":"update","type":"pkg:index:Thing",
             "urn":"urn:pulumi:dev::app::pkg:index:Thing::a::b"}
            """);

    RunChanges changes =
        deriver.derive(
            List.of(event(1, "resourcePre", tofu), event(2, "resourcePre", pulumi)), 32, false);

    assertEquals(
        List.of("aws_instance.node[\"2001:db8::1\"]", "a::b"),
        changes.changed().stream().map(RunChanges.ResourceChange::name).toList());
  }

  @Test
  void foldsReplacementSubstepsAndKeepsThePreEventDiff() throws Exception {
    String urn = "urn:pulumi:dev::app::pkg:index:Thing::main";
    JsonNode create =
        mapper.readTree(
            """
            {"op":"create-replacement","urn":"%s","type":"pkg:index:Thing",
             "old":{"inputs":{"size":1}},"new":{"inputs":{"size":2}},"diffs":["size"]}
            """
                .formatted(urn));
    JsonNode delete =
        mapper.readTree(
            """
            {"op":"delete-replaced","urn":"%s","type":"pkg:index:Thing"}
            """
                .formatted(urn));

    RunChanges changes =
        deriver.derive(
            List.of(event(1, "resourcePre", create), event(2, "resOutputs", delete)), 32, false);

    assertEquals(1, changes.changed().size());
    assertEquals("replace", changes.changed().getFirst().op());
    assertEquals("size", changes.changed().getFirst().properties().getFirst().path());
  }

  @Test
  void keepsARefreshWithARealDiffAheadOfATerminalSameVisit() throws Exception {
    String urn = "urn:pulumi:dev::app::pkg:index:Thing::main";
    JsonNode refresh =
        mapper.readTree(
            """
            {"op":"refresh","urn":"%s","type":"pkg:index:Thing",
             "old":{"inputs":{"size":1}},"new":{"inputs":{"size":2}},"diffs":["size"]}
            """
                .formatted(urn));
    JsonNode same =
        mapper.readTree(
            """
            {"op":"same","urn":"%s","type":"pkg:index:Thing"}
            """
                .formatted(urn));

    RunChanges changes =
        deriver.derive(
            List.of(event(1, "resourcePre", refresh), event(2, "resOutputs", same)), 32, false);

    assertEquals(1, changes.changed().size());
    assertEquals("refresh", changes.changed().getFirst().op());
  }

  @Test
  void classifiesNoDiffRefreshByTheRunKind() throws Exception {
    String urn = "urn:pulumi:dev::app::pkg:index:Thing::main";
    JsonNode refresh =
        mapper.readTree(
            """
            {"op":"refresh","urn":"%s","type":"pkg:index:Thing"}
            """
                .formatted(urn));
    JsonNode same =
        mapper.readTree(
            """
            {"op":"same","urn":"%s","type":"pkg:index:Thing"}
            """
                .formatted(urn));
    List<StoredEvent> events =
        List.of(event(1, "resourcePre", refresh), event(2, "resOutputs", same));

    RunChanges refreshPhase = deriver.derive(events, 32, false);
    assertEquals(1, refreshPhase.activity().size());
    assertEquals("refresh", refreshPhase.activity().getFirst().op());

    RunChanges standaloneRefresh = deriver.derive(events, 32, true);
    assertEquals(1, standaloneRefresh.unchanged().size());
    assertEquals("same", standaloneRefresh.unchanged().getFirst().op());
  }

  @Test
  void derivesFinalStackOutputsAndMasksUnknownAndSecretValues() throws Exception {
    JsonNode metadata =
        mapper.readTree(
            """
            {"op":"same","urn":"urn:pulumi:dev::app::pulumi:pulumi:Stack::app-dev",
             "type":"pulumi:pulumi:Stack",
             "old":{"outputs":{"endpoint":"old","removed":1}},
             "new":{"outputs":{
               "endpoint":"new",
               "token":"04da6b54-80e4-46f7-96ec-b56ff0331ba9",
               "password":{"%s":"%s","value":"do-not-render"}
             }}}
            """
                .formatted(SecretSentinel.SIG_KEY, SecretSentinel.SECRET));

    RunChanges changes = deriver.derive(List.of(event(1, "resOutputs", metadata)), 32, false);

    assertEquals(
        List.of("endpoint", "password", "removed", "token"),
        changes.outputs().stream().map(RunChanges.OutputChange::key).toList());
    assertEquals("update", output(changes, "endpoint").kind());
    assertEquals("remove", output(changes, "removed").kind());
    assertEquals("\"[unknown]\"", output(changes, "token").newValue().toString());
    assertEquals("\"[secret]\"", output(changes, "password").newValue().toString());
  }

  @Test
  void derivesChangedTopLevelInputsWhenTheProviderSuppliesNoDiffMetadata() throws Exception {
    JsonNode metadata =
        mapper.readTree(
            """
            {"op":"create","urn":"urn:pulumi:dev::app::pkg:index:Thing::main",
             "type":"pkg:index:Thing","old":{"inputs":{}},
             "new":{"inputs":{"name":"main","__defaults":["name"]}}}
            """);

    RunChanges.ResourceChange resource =
        deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false).changed().getFirst();

    assertEquals(
        List.of("__defaults", "name"),
        resource.properties().stream().map(RunChanges.PropertyChange::path).toList());
    assertTrue(property(resource, "__defaults").internal());
    assertEquals("unknown", property(resource, "name").kind());
  }

  @Test
  void anExplicitlyEmptyDetailedDiffSuppressesTheFallback() throws Exception {
    JsonNode metadata =
        mapper.readTree(
            """
            {"op":"update","urn":"urn:pulumi:dev::app::pkg:index:Thing::main",
             "type":"pkg:index:Thing","old":{"inputs":{"name":"old"}},
             "new":{"inputs":{"name":"new"}},"detailedDiff":{}}
            """);

    RunChanges.ResourceChange resource =
        deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false).changed().getFirst();

    assertTrue(resource.properties().isEmpty());
  }

  @Test
  void masksEveryUnknownValueSentinelFromPulumiRpc() {
    for (String unknown :
        List.of(
            "1c4a061d-8072-4f0a-a4cb-0ff528b18fe7",
            "3eeb2bf0-c639-47a8-9e75-3b44932eb421",
            "04da6b54-80e4-46f7-96ec-b56ff0331ba9",
            "6a19a0b0-7e62-4c92-b797-7f8e31da9cc2",
            "030794c1-ac77-496b-92df-f27374a8bd58",
            "e48ece36-62e2-4504-bad9-02848725956a",
            "dd056dcd-154b-4c76-9bd3-c8f88648b5ff")) {
      assertEquals(
          "\"[unknown]\"", SecretSentinel.redact(mapper.valueToTree(unknown), 32).toString());
    }
  }

  private StoredEvent event(int sequence, String kind, JsonNode metadata) {
    ObjectNode payload = mapper.createObjectNode();
    payload.set(kind + "Event", mapper.createObjectNode().set("metadata", metadata));
    return new StoredEvent(sequence, kind, null, payload);
  }

  private static RunChanges.PropertyChange property(
      RunChanges.ResourceChange resource, String path) {
    return resource.properties().stream()
        .filter(property -> path.equals(property.path()))
        .findFirst()
        .orElseThrow();
  }

  private static RunChanges.OutputChange output(RunChanges changes, String key) {
    return changes.outputs().stream()
        .filter(output -> key.equals(output.key()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aHiddenPathBelowASecretWrapperDoesNotUnwrapTheSecret() throws Exception {
    String wrapper =
        "{\""
            + SecretSentinel.SIG_KEY
            + "\":\""
            + SecretSentinel.OUTPUT_VALUE
            + "\",\"secret\":true,\"value\":\"do-not-render\"}";
    JsonNode metadata =
        mapper.readTree(
            """
            {
              "op":"update",
              "urn":"urn:pulumi:dev::app::pkg:index:Thing::main",
              "type":"pkg:index:Thing",
              "old":{"inputs":{"config":%s},"hideDiffs":["config.secret"]},
              "new":{"inputs":{"config":%s}},
              "detailedDiff":{"config":{"diffKind":"update","inputDiff":true}}
            }
            """
                .formatted(wrapper, wrapper));

    RunChanges changes = deriver.derive(List.of(event(1, "resourcePre", metadata)), 32, false);

    RunChanges.PropertyChange property = changes.changed().getFirst().properties().getFirst();
    assertTrue(property.secret());
    assertEquals("[secret]", property.oldValue().asText());
    assertEquals("[secret]", property.newValue().asText());
  }
}
