package app.statedb.persistence.tofu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.events.UpdateEventView;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

public class TofuPlanTest {

  public static final String PLAN =
      """
      {
        "format_version": "1.2",
        "terraform_version": "1.9.0",
        "variables": {"db_password": {"value": "var-plaintext"}},
        "resource_changes": [
          {
            "address": "random_pet.name", "mode": "managed", "type": "random_pet", "name": "name",
            "provider_name": "registry.opentofu.org/hashicorp/random",
            "change": {
              "actions": ["delete", "create"],
              "before": {"id": "fond-cat", "length": 2, "keepers": {"seed": "a"}},
              "after": {"length": 3, "keepers": {"seed": "a"}},
              "after_unknown": {"id": true, "keepers": {}},
              "before_sensitive": {"keepers": {}},
              "after_sensitive": {"keepers": {}},
              "replace_paths": [["length"]]
            }
          },
          {
            "address": "aws_db_instance.main", "mode": "managed", "type": "aws_db_instance",
            "name": "main", "provider_name": "registry.terraform.io/hashicorp/aws",
            "change": {
              "actions": ["update"],
              "before": {"id": "db-1", "password": "old-plaintext", "size": 10},
              "after": {"id": "db-1", "password": "new-plaintext", "size": 10},
              "after_unknown": {},
              "before_sensitive": {"password": true},
              "after_sensitive": {"password": true}
            }
          },
          {
            "address": "module.net.aws_vpc.this[0]", "module_address": "module.net",
            "mode": "managed", "type": "aws_vpc", "name": "this", "index": 0,
            "provider_name": "registry.terraform.io/hashicorp/aws",
            "change": {
              "actions": ["create"], "before": null,
              "after": {"cidr_block": "10.0.0.0/16", "tags": null},
              "after_unknown": {"id": true}, "before_sensitive": false, "after_sensitive": {}
            }
          },
          {
            "address": "random_id.kept", "mode": "managed", "type": "random_id", "name": "kept",
            "provider_name": "registry.opentofu.org/hashicorp/random",
            "change": {
              "actions": ["no-op"], "before": {"id": "k"}, "after": {"id": "k"},
              "after_unknown": {}, "before_sensitive": {}, "after_sensitive": {}
            }
          },
          {
            "address": "aws_s3_bucket.old", "mode": "managed", "type": "aws_s3_bucket",
            "name": "old", "provider_name": "registry.terraform.io/hashicorp/aws",
            "change": {
              "actions": ["delete"], "before": {"id": "bucket"}, "after": null,
              "after_unknown": {}, "before_sensitive": {}, "after_sensitive": false
            }
          }
        ],
        "output_changes": {
          "endpoint": {"actions": ["no-op"], "before": "https://a", "after": "https://a",
                       "after_unknown": false, "before_sensitive": false, "after_sensitive": false},
          "password": {"actions": ["update"], "before": "old-out", "after": "new-out",
                       "after_unknown": false, "before_sensitive": true, "after_sensitive": true},
          "vpc_id": {"actions": ["create"], "before": null, "after": null,
                     "after_unknown": true, "before_sensitive": false, "after_sensitive": false}
        }
      }
      """;

  private static RunChanges changesOf(String resourceChange) {
    String plan =
        """
        {"format_version": "1.2", "resource_changes": [%s]}
        """
            .formatted(resourceChange);
    var events = TofuPlan.parse(plan.getBytes(StandardCharsets.UTF_8)).orElseThrow().events("prod");
    return new RunChangeDeriver()
        .derive(
            events.stream()
                .map(UpdateEventView::new)
                .map(v -> new StoredEvent(v.sequence(), v.kind(), v.severity(), v.payload()))
                .toList(),
            8,
            false);
  }

  private static String change(String actions, String replacePaths, String before, String after) {
    return """
        {"address": "aws_db_instance.main", "mode": "managed", "type": "aws_db_instance",
         "name": "main", "provider_name": "registry.terraform.io/hashicorp/aws",
         "change": {"actions": %s, "before": %s, "after": %s, "after_unknown": {},
                    "before_sensitive": {}, "after_sensitive": {}, "replace_paths": %s}}
        """
        .formatted(actions, before, after, replacePaths);
  }

  @Test
  void aForgetWithACreateIsAReplacementInEitherOrder() {
    for (String actions : List.of("[\"create\", \"forget\"]", "[\"forget\", \"create\"]")) {
      String before = "{\"engine\": \"a\"}";
      String after = "{\"engine\": \"b\"}";
      RunChanges.ResourceChange resource =
          changesOf(change(actions, "[[\"engine\"]]", before, after)).changed().getFirst();
      assertEquals("replace", resource.op(), actions);
      assertEquals(List.of("engine"), resource.replaceReasons(), actions);
    }
  }

  @Test
  void aReplacePathUnderASensitiveValueNamesOnlyTheSensitiveAncestor() {
    String nested = "{\"credentials\": {\"private-customer-id\": true}}";
    // Each pair is the plan's before_sensitive and after_sensitive; either side may mask.
    List<List<String>> masks =
        List.of(
            List.of("{\"credentials\": true}", "{\"credentials\": true}"),
            List.of("{\"credentials\": true}", "{}"),
            List.of("{}", "{\"credentials\": true}"),
            List.of("true", nested),
            List.of(nested, "true"));
    for (List<String> mask : masks) {
      String resourceChange =
          """
          {"address": "aws_db_instance.main", "mode": "managed", "type": "aws_db_instance",
           "name": "main", "provider_name": "registry.terraform.io/hashicorp/aws",
           "change": {"actions": ["delete", "create"],
                      "before": {"credentials": {"private-customer-id": "a"}},
                      "after": {"credentials": {"private-customer-id": "b"}},
                      "after_unknown": {}, "before_sensitive": %s, "after_sensitive": %s,
                      "replace_paths": [["credentials", "private-customer-id"]]}}
          """
              .formatted(mask.get(0), mask.get(1));
      String plan = "{\"format_version\": \"1.2\", \"resource_changes\": [" + resourceChange + "]}";
      var events = TofuPlan.parse(plan.getBytes(StandardCharsets.UTF_8)).orElseThrow().events("p");
      // A side that is not masked still holds the key in its inputs; the diff must not name it.
      String diff =
          events
              .getFirst()
              .path("resourcePreEvent")
              .path("metadata")
              .path("detailedDiff")
              .toString();
      assertFalse(diff.contains("private-customer-id"), mask.toString());
      assertEquals(
          List.of("credentials"),
          changesOf(resourceChange).changed().getFirst().replaceReasons(),
          mask.toString());
    }
  }

  @Test
  void aTerraformAddressWithColonsKeepsItsFullName() {
    String resourceChange =
        """
        {"address": "aws_instance.node[\\"2001:db8::1\\"]", "mode": "managed",
         "type": "aws_instance", "name": "node", "index": "2001:db8::1",
         "provider_name": "registry.terraform.io/hashicorp/aws",
         "change": {"actions": ["delete"], "before": {"id": "i"}, "after": null,
                    "after_unknown": {}, "before_sensitive": {}, "after_sensitive": false}}
        """;
    assertEquals(
        "aws_instance.node[\"2001:db8::1\"]",
        changesOf(resourceChange).changed().getFirst().name());
  }

  @Test
  void aNestedReplacePathNamesTheNestedAttribute() {
    RunChanges.ResourceChange resource =
        changesOf(
                change(
                    "[\"delete\", \"create\"]",
                    "[[\"network_interface\", 0, \"subnet_id\"], [\"tags\", \"a.b\"]]",
                    "{\"network_interface\": [{\"subnet_id\": \"s-1\", \"x\": 1}],"
                        + " \"tags\": {\"a.b\": \"1\"}}",
                    "{\"network_interface\": [{\"subnet_id\": \"s-2\", \"x\": 1}],"
                        + " \"tags\": {\"a.b\": \"2\"}}"))
            .changed()
            .getFirst();
    assertEquals(
        List.of("network_interface[0].subnet_id", "tags[\"a.b\"]"), resource.replaceReasons());
    RunChanges.PropertyChange top =
        resource.properties().stream()
            .filter(p -> p.path().equals("network_interface"))
            .findFirst()
            .orElseThrow();
    assertEquals("update", top.kind(), "only the nested attribute forces the replacement");
  }

  @Test
  void aPlanReadsAsAPreviewWithMaskedValues() {
    TofuPlan plan = TofuPlan.parse(PLAN.getBytes(StandardCharsets.UTF_8)).orElseThrow();
    assertEquals("1.9.0", plan.cliVersion());
    var events = plan.events("prod");
    String stored = events.toString();
    for (String plaintext :
        List.of("old-plaintext", "new-plaintext", "old-out", "new-out", "var-plaintext")) {
      assertFalse(stored.contains(plaintext), plaintext);
    }

    RunChanges changes =
        new RunChangeDeriver()
            .derive(
                events.stream()
                    .map(UpdateEventView::new)
                    .map(v -> new StoredEvent(v.sequence(), v.kind(), v.severity(), v.payload()))
                    .toList(),
                8,
                false);
    assertEquals(
        List.of("replace", "update", "create", "delete"),
        changes.changed().stream().map(RunChanges.ResourceChange::op).toList());
    assertEquals(
        List.of("random_id.kept"),
        changes.unchanged().stream().map(RunChanges.ResourceChange::name).toList());

    RunChanges.ResourceChange pet = changes.changed().getFirst();
    assertEquals("urn:tofu:prod::random:random_pet::random_pet.name", pet.urn());
    assertEquals(
        List.of("id", "length"),
        pet.properties().stream().map(RunChanges.PropertyChange::path).toList());
    assertEquals("[unknown]", pet.properties().getFirst().newValue().asText());
    assertEquals("update-replace", pet.properties().get(1).kind());

    RunChanges.PropertyChange password = changes.changed().get(1).properties().getFirst();
    assertEquals("password", password.path());
    assertTrue(password.secret());
    assertEquals("[secret]", password.newValue().asText());

    RunChanges.ResourceChange vpc = changes.changed().get(2);
    assertEquals("aws:aws_vpc", vpc.type());
    assertEquals("module.net.aws_vpc.this[0]", vpc.name());
    assertEquals(
        List.of("cidr_block", "id"),
        vpc.properties().stream().map(RunChanges.PropertyChange::path).toList());

    assertEquals(
        List.of("same", "update", "add"),
        changes.outputs().stream().map(RunChanges.OutputChange::kind).toList());
    assertEquals("[secret]", changes.outputs().get(1).newValue().asText());
    assertEquals("[unknown]", changes.outputs().get(2).newValue().asText());
  }

  @Test
  void onlyAPlanParses() {
    assertTrue(TofuPlan.parse("{\"version\": 4}".getBytes(StandardCharsets.UTF_8)).isEmpty());
    assertTrue(TofuPlan.parse("not json".getBytes(StandardCharsets.UTF_8)).isEmpty());
  }

  public static final String NO_CHANGES =
      """
      {"format_version": "1.2", "terraform_version": "1.9.0", "resource_changes": [
        {"address": "terraform_data.net", "mode": "managed", "type": "terraform_data",
         "name": "net", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["no-op"], "before": {}, "after": {}}}],
        "output_changes": {"id": {"actions": ["no-op"]}}}
      """;

  @Test
  void anImportOrAMoveIsAChangeButANoOpIsNot() {
    assertFalse(plan(NO_CHANGES).makesChanges());
    assertTrue(plan(PLAN).makesChanges());
    String imported =
        NO_CHANGES.replace("\"after\": {}", "\"after\": {}, \"importing\": {\"id\": \"n\"}");
    assertTrue(plan(imported).makesChanges());
    String moved =
        NO_CHANGES.replace(
            "\"change\"", "\"previous_address\": \"terraform_data.old\", \"change\"");
    assertTrue(plan(moved).makesChanges());
  }

  @Test
  void anImportOrAForgetIsCountedByItsOwnOpInTheSummary() {
    String imported =
        NO_CHANGES.replace("\"after\": {}", "\"after\": {}, \"importing\": {\"id\": \"n\"}");
    String forgotten =
        NO_CHANGES.replace(
            "\"actions\": [\"no-op\"], \"before\"", "\"actions\": [\"forget\"], \"before\"");
    for (String[] expected : new String[][] {{imported, "import"}, {forgotten, "discard"}}) {
      var resourceChanges =
          plan(expected[0]).events("net").getLast().path("summaryEvent").path("resourceChanges");
      assertEquals(1, resourceChanges.path(expected[1]).asInt(), expected[1]);
      assertEquals(0, resourceChanges.path("same").asInt(), expected[1]);
    }
  }

  @Test
  void aMoveOrAnImportedIdIsPartOfTheChangesComparedAcrossPlans() {
    String moved =
        NO_CHANGES.replace(
            "\"change\"", "\"previous_address\": \"terraform_data.old\", \"change\"");
    assertFalse(Arrays.equals(plan(NO_CHANGES).canonicalChanges(), plan(moved).canonicalChanges()));
    String imported =
        NO_CHANGES.replace("\"after\": {}", "\"after\": {}, \"importing\": {\"id\": \"n\"}");
    assertFalse(
        Arrays.equals(
            plan(imported).canonicalChanges(),
            plan(imported.replace("\"id\": \"n\"", "\"id\": \"m\"")).canonicalChanges()));
  }

  @Test
  void aResourceThatOnlyMovesIsAMoveFromItsPreviousAddress() {
    String moved =
        "{\"address\": \"terraform_data.net\", \"previous_address\": \"terraform_data.old\","
            + " \"mode\": \"managed\", \"type\": \"terraform_data\", \"name\": \"net\","
            + " \"change\": {\"actions\": [\"no-op\"], \"before\": {}, \"after\": {}}}";
    RunChanges.ResourceChange resource = changesOf(moved).changed().getFirst();
    assertEquals("move", resource.op());
    assertEquals("terraform_data.net", resource.name());
    assertEquals("terraform_data.old", RunChangeDeriver.resourceName(resource.movedFrom()));
    assertTrue(changesOf(moved.replace("\"previous_address\"", "\"x\"")).changed().isEmpty());
  }

  @Test
  void aResourceThatMovesAndChangesKeepsItsChangeAndNamesItsPreviousAddress() {
    String moved =
        "{\"address\": \"terraform_data.net\", \"previous_address\": \"terraform_data.old\","
            + " \"mode\": \"managed\", \"type\": \"terraform_data\", \"name\": \"net\","
            + " \"change\": {\"actions\": [\"update\"], \"before\": {\"a\": 1},"
            + " \"after\": {\"a\": 2}}}";
    RunChanges.ResourceChange resource = changesOf(moved).changed().getFirst();
    assertEquals("update", resource.op());
    assertEquals("terraform_data.old", RunChangeDeriver.resourceName(resource.movedFrom()));
  }

  @Test
  void aDriftEntryWithAPreviousAddressIsNotAMove() {
    String drift =
        """
        {"format_version": "1.2", "resource_drift": [
          {"address": "terraform_data.net", "previous_address": "terraform_data.old",
           "mode": "managed", "type": "terraform_data", "name": "net",
           "change": {"actions": ["no-op"], "before": {}, "after": {}}}]}
        """;
    TofuPlan plan = TofuPlan.parseRefreshOnly(drift.getBytes(StandardCharsets.UTF_8)).orElseThrow();
    assertEquals(0, plan.driftedResources());
    assertFalse(plan.driftEvents("prod").toString().contains("move"));
  }

  private static String marked(String beforeSensitive, String afterSensitive) {
    return """
        {"address": "terraform_data.cfg", "mode": "managed", "type": "terraform_data",
         "name": "cfg", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["update"],
                    "before": {"input": {"value": "old-secret", "region": "us"}},
                    "after": {"input": {"value": "new-secret", "region": "eu"}},
                    "after_unknown": {}, "before_sensitive": %s, "after_sensitive": %s}}
        """
        .formatted(beforeSensitive, afterSensitive);
  }

  private static RunChanges.PropertyChange input(String beforeSensitive, String afterSensitive) {
    RunChanges.PropertyChange input =
        changesOf(marked(beforeSensitive, afterSensitive))
            .changed()
            .getFirst()
            .properties()
            .getFirst();
    assertEquals("input", input.path());
    String shown = input.oldValue() + " " + input.newValue();
    assertFalse(shown.contains("old-secret"), shown);
    assertFalse(shown.contains("new-secret"), shown);
    assertTrue(input.secret());
    assertTrue(input.oldPresent());
    assertTrue(input.newPresent());
    return input;
  }

  @Test
  void aValueMarkedSensitiveOnOnlyOneSideIsMaskedOnBothSides() {
    String partial = "{\"input\": {\"value\": true}}";
    // The CLI renders such an attribute as sensitive whichever side carries the mark.
    for (RunChanges.PropertyChange input :
        List.of(
            input("{}", partial),
            input(partial, "{}"),
            input("{\"input\": true}", partial),
            input(partial, "{\"input\": true}"))) {
      for (var shown : List.of(input.oldValue(), input.newValue())) {
        // Masked as a whole, or down to the value; never the plaintext.
        assertEquals("[secret]", shown.isTextual() ? shown.asText() : shown.path("value").asText());
      }
    }
  }

  @Test
  void anElementThatShiftsPositionIsMaskedIfEitherSideMarksAnyElement() {
    String shifted =
        """
        {"address": "terraform_data.cfg", "mode": "managed", "type": "terraform_data",
         "name": "cfg", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["update"],
                    "before": {"input": ["secret-a"]},
                    "after": {"input": ["public-b", "secret-a"]},
                    "after_unknown": {}, "before_sensitive": {"input": [false]},
                    "after_sensitive": {"input": [false, true]}}}
        """;
    RunChanges.PropertyChange input =
        changesOf(shifted).changed().getFirst().properties().getFirst();
    String shown = input.oldValue() + " " + input.newValue();
    assertFalse(shown.contains("secret-a"), shown);
    assertTrue(input.secret());
  }

  @Test
  void anArrayWhoseElementIsMarkedOnBothSidesKeepsItsOtherElements() {
    String same =
        """
        {"address": "terraform_data.cfg", "mode": "managed", "type": "terraform_data",
         "name": "cfg", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["update"],
                    "before": {"items": [{"password": "old-pw", "name": "a"}]},
                    "after": {"items": [{"password": "new-pw", "name": "b"}]},
                    "after_unknown": {}, "before_sensitive": {"items": [{"password": true}]},
                    "after_sensitive": {"items": [{"password": true}]}}}
        """;
    RunChanges.PropertyChange items = changesOf(same).changed().getFirst().properties().getFirst();
    assertEquals("a", items.oldValue().path(0).path("name").asText());
    assertEquals("b", items.newValue().path(0).path("name").asText());
    assertFalse((items.oldValue() + " " + items.newValue()).contains("-pw"));
  }

  @Test
  void aSensitiveValueThatIsStillUnknownIsStillMarkedSecret() {
    String created =
        """
        {"address": "terraform_data.cfg", "mode": "managed", "type": "terraform_data",
         "name": "cfg", "provider_name": "terraform.io/builtin/terraform",
         "change": {"actions": ["create"], "before": null, "after": {},
                    "after_unknown": {"input": true}, "before_sensitive": false,
                    "after_sensitive": {"input": true}}}
        """;
    assertTrue(changesOf(created).changed().getFirst().properties().getFirst().secret());
  }

  @Test
  void anOutputMarkedSensitiveOnOnlyOneSideIsMaskedOnBothSides() {
    for (String marks :
        List.of(
            "\"before_sensitive\": false, \"after_sensitive\": true",
            "\"before_sensitive\": true, \"after_sensitive\": false")) {
      String plan =
          """
          {"format_version": "1.2", "output_changes": {"password": {"actions": ["update"],
           "before": "old-out", "after": "new-out", "after_unknown": false, %s}}}
          """
              .formatted(marks);
      var events = plan(plan).events("prod");
      assertFalse(events.toString().contains("old-out"), marks);
      assertFalse(events.toString().contains("new-out"), marks);
    }
  }

  private static TofuPlan plan(String json) {
    return TofuPlan.parse(json.getBytes(StandardCharsets.UTF_8)).orElseThrow();
  }

  public static final String REFRESH_ONLY_PLAN =
      """
      {
        "format_version": "1.2",
        "terraform_version": "1.10.5",
        "resource_drift": [
          {
            "address": "aws_db_instance.main", "mode": "managed", "type": "aws_db_instance",
            "name": "main", "provider_name": "registry.terraform.io/hashicorp/aws",
            "change": {
              "actions": ["update"],
              "before": {"id": "db-1", "password": "old-plaintext", "size": 10, "arn": "a"},
              "after": {"id": "db-1", "password": "new-plaintext", "size": 20, "arn": null},
              "after_unknown": {"arn": true},
              "before_sensitive": {"password": true},
              "after_sensitive": {"password": true}
            }
          },
          {
            "address": "aws_instance.web", "mode": "managed", "type": "aws_instance",
            "name": "web", "deposed": "00000001",
            "provider_name": "registry.terraform.io/hashicorp/aws",
            "change": {
              "actions": ["delete"], "before": {"id": "i-1"}, "after": null,
              "after_unknown": {}, "before_sensitive": {}, "after_sensitive": false
            }
          }
        ],
        "output_changes": {
          "endpoint": {"actions": ["no-op"], "before": "https://a", "after": "https://a",
                       "after_unknown": false, "before_sensitive": false, "after_sensitive": false},
          "token": {"actions": ["update"], "before": "old-out", "after": "new-out",
                    "after_unknown": false, "before_sensitive": true, "after_sensitive": true}
        }
      }
      """;

  @Test
  void aRefreshOnlyPlanReadsAsDriftWithMaskedValues() {
    TofuPlan plan =
        TofuPlan.parseRefreshOnly(REFRESH_ONLY_PLAN.getBytes(StandardCharsets.UTF_8)).orElseThrow();
    assertEquals(2, plan.driftedResources());
    assertEquals(1, plan.changedOutputs());
    var events = plan.driftEvents("prod");
    assertEquals(1, events.getLast().path("summaryEvent").path("outputChanges").asInt());
    String stored = events.toString();
    for (String plaintext : List.of("old-plaintext", "new-plaintext", "old-out", "new-out")) {
      assertFalse(stored.contains(plaintext), plaintext);
    }

    RunChanges changes =
        new RunChangeDeriver()
            .derive(
                events.stream()
                    .map(UpdateEventView::new)
                    .map(v -> new StoredEvent(v.sequence(), v.kind(), v.severity(), v.payload()))
                    .toList(),
                8,
                true);
    assertEquals(
        List.of("update", "delete"),
        changes.changed().stream().map(RunChanges.ResourceChange::op).toList());

    RunChanges.ResourceChange db = changes.changed().getFirst();
    assertTrue(db.stateful());
    assertEquals(
        List.of("arn", "password", "size"),
        db.properties().stream().map(RunChanges.PropertyChange::path).toList());
    assertEquals("[unknown]", db.properties().getFirst().newValue().asText());
    assertTrue(db.properties().get(1).secret());
    assertEquals("[secret]", db.properties().get(1).newValue().asText());
    assertEquals(20, db.properties().get(2).newValue().asInt());

    assertEquals("aws_instance.web (deposed 00000001)", changes.changed().get(1).name());

    assertEquals(
        List.of("same", "update"),
        changes.outputs().stream().map(RunChanges.OutputChange::kind).toList());
    assertEquals("[secret]", changes.outputs().get(1).newValue().asText());
  }

  @Test
  void aCleanRefreshOnlyPlanHasNoDrift() {
    TofuPlan plan =
        TofuPlan.parseRefreshOnly(
                "{\"format_version\":\"1.2\",\"terraform_version\":\"1.9.0\"}"
                    .getBytes(StandardCharsets.UTF_8))
            .orElseThrow();
    assertEquals(0, plan.driftedResources());
    assertEquals(0, plan.changedOutputs());
    assertEquals(1, plan.driftEvents("prod").size());
    assertTrue(
        plan.driftEvents("prod")
            .getLast()
            .path("summaryEvent")
            .path("outputChanges")
            .isMissingNode());
    assertTrue(TofuPlan.parseRefreshOnly("{}".getBytes(StandardCharsets.UTF_8)).isEmpty());
    assertTrue(
        TofuPlan.parseRefreshOnly(
                "{\"format_version\":\"1.2\",\"resource_drift\":{}}"
                    .getBytes(StandardCharsets.UTF_8))
            .isEmpty());
  }

  @Test
  void stateOrAnErroredPlanIsNotADriftCheck() {
    for (String body :
        List.of(
            "{\"format_version\":\"1.0\",\"terraform_version\":\"1.9.0\",\"values\":{}}",
            "{\"format_version\":\"1.2\",\"errored\":true}")) {
      assertTrue(TofuPlan.parseRefreshOnly(body.getBytes(StandardCharsets.UTF_8)).isEmpty(), body);
    }
  }
}
