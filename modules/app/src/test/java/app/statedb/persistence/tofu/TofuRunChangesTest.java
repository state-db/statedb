package app.statedb.persistence.tofu;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.report.ChangeReport;
import app.statedb.persistence.report.RunChanges;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class TofuRunChangesTest {

  private static Optional<TofuStateDocument> state(
      int serial, String password, boolean attributeMarked, String output, boolean outputMarked) {
    String sensitive =
        attributeMarked ? "[[{\"type\": \"get_attr\", \"value\": \"password\"}]]" : "[]";
    String json =
        """
        {"version": 4, "terraform_version": "1.9.0", "serial": %d, "lineage": "l",
         "outputs": {"token": {"value": "%s", "type": "string", "sensitive": %s}},
         "resources": [{"mode": "managed", "type": "aws_db_instance", "name": "main",
           "provider": "provider[\\"registry.terraform.io/hashicorp/aws\\"]",
           "instances": [{"attributes": {"id": "db-1", "password": "%s"},
                          "sensitive_attributes": %s}]}]}
        """
            .formatted(serial, output, outputMarked, password, sensitive);
    return TofuStateDocument.parse(json.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void aValueThatGainsOrLosesItsMarkIsMaskedOnBothSides() {
    for (boolean gains : new boolean[] {true, false}) {
      RunChanges changes =
          TofuRunChanges.between(
              state(1, "old-pw", !gains, "old-out", !gains),
              state(2, "new-pw", gains, "new-out", gains),
              "net",
              8);
      String shown = changes.toString();
      for (String plaintext : new String[] {"old-pw", "new-pw", "old-out", "new-out"}) {
        assertFalse(shown.contains(plaintext), plaintext + " when gaining a mark: " + gains);
      }
      RunChanges.PropertyChange password =
          changes.changed().getFirst().properties().stream()
              .filter(property -> property.path().equals("password"))
              .findFirst()
              .orElseThrow();
      assertTrue(password.secret());
      assertTrue(password.oldPresent());
      assertTrue(password.newPresent());
    }
  }

  private static Optional<TofuStateDocument> nested(String attributes, String marked) {
    String json =
        """
        {"version": 4, "terraform_version": "1.9.0", "serial": 1, "lineage": "l", "outputs": {},
         "resources": [{"mode": "managed", "type": "aws_db_instance", "name": "main",
           "provider": "provider[\\"registry.terraform.io/hashicorp/aws\\"]",
           "instances": [{"attributes": %s, "sensitive_attributes": %s}]}]}
        """
            .formatted(attributes, marked);
    return TofuStateDocument.parse(json.getBytes(StandardCharsets.UTF_8));
  }

  private static String path(String... keys) {
    StringBuilder steps = new StringBuilder();
    for (String key : keys) {
      steps.append(steps.length() == 0 ? "" : ", ");
      steps.append("{\"type\": \"get_attr\", \"value\": \"").append(key).append("\"}");
    }
    return "[[" + steps + "]]";
  }

  @Test
  void aKeyThatHoldsADotIsNotTakenForANestedKey() {
    // The mark moves from key "a.b" to nested a -> b, so neither side may show the other's secret.
    String before = "{\"id\": \"x\", \"cfg\": {\"a.b\": \"dot-1\", \"a\": {\"b\": \"nested-1\"}}}";
    String after = "{\"id\": \"x\", \"cfg\": {\"a.b\": \"dot-2\", \"a\": {\"b\": \"nested-2\"}}}";
    RunChanges changes =
        TofuRunChanges.between(
            nested(before, path("cfg", "a.b")), nested(after, path("cfg", "a", "b")), "net", 8);
    for (String value : new String[] {"dot-1", "nested-1", "dot-2", "nested-2"}) {
      assertFalse(changes.toString().contains(value), value + " in " + changes);
    }
  }

  @Test
  void marksBeyondTheScanDepthMaskBothSides() {
    String before = "{\"id\": \"x\", \"cfg\": {\"x\": \"old-deep\"}}";
    String after = "{\"id\": \"x\", \"cfg\": {\"x\": {\"y\": {\"z\": \"old-deep\"}}}}";
    RunChanges changes =
        TofuRunChanges.between(
            nested(before, "[]"), nested(after, path("cfg", "x", "y", "z")), "net", 2);
    assertFalse(changes.toString().contains("old-deep"), changes.toString());
  }

  private static Optional<TofuStateDocument> at(String address, String value) {
    String type = address.substring(0, address.indexOf('.'));
    String name = address.substring(address.indexOf('.') + 1);
    String provider =
        type.equals("terraform_data")
            ? "terraform.io/builtin/terraform"
            : "registry.terraform.io/hashicorp/null";
    String json =
        """
        {"version": 4, "terraform_version": "1.9.0", "serial": 1, "lineage": "l", "outputs": {},
         "resources": [{"mode": "managed", "type": "%s", "name": "%s",
           "provider": "provider[\\"%s\\"]",
           "instances": [{"attributes": {"id": "x", "input": "%s"}}]}]}
        """
            .formatted(type, name, provider, value);
    return TofuStateDocument.parse(json.getBytes(StandardCharsets.UTF_8));
  }

  private static Optional<TofuStateDocument> keyed(String type, String name, String... keys) {
    String provider =
        type.equals("terraform_data")
            ? "terraform.io/builtin/terraform"
            : "registry.terraform.io/hashicorp/null";
    String instances =
        Arrays.stream(keys)
            .map(k -> "{\"index_key\": \"" + k + "\", \"attributes\": {\"id\": \"x\"}}")
            .collect(Collectors.joining(","));
    String json =
        """
        {"version": 4, "terraform_version": "1.9.0", "serial": 1, "lineage": "l", "outputs": {},
         "resources": [{"mode": "managed", "type": "%s", "name": "%s",
           "provider": "provider[\\"%s\\"]", "instances": [%s]}]}
        """
            .formatted(type, name, provider, instances);
    return TofuStateDocument.parse(json.getBytes(StandardCharsets.UTF_8));
  }

  private static final String OLD = "urn:tofu:net::terraform:terraform_data::terraform_data.old";
  private static final String NEW = "urn:tofu:net::terraform:terraform_data::terraform_data.net";

  @Test
  void aResourceTheAppliedPlanMovedIsOneMoveNotACreateAndADelete() {
    RunChanges changes =
        TofuRunChanges.between(
            at("terraform_data.old", "a"),
            at("terraform_data.net", "a"),
            "net",
            8,
            moves(NEW, OLD));
    assertEquals(1, changes.changed().size(), changes.toString());
    RunChanges.ResourceChange moved = changes.changed().getFirst();
    assertEquals("move", moved.op());
    assertEquals(NEW, moved.urn());
    assertEquals(OLD, moved.movedFrom());
  }

  @Test
  void aResourceTheAppliedPlanMovedAndChangedIsOneUpdateFromItsOldAddress() {
    RunChanges changes =
        TofuRunChanges.between(
            at("terraform_data.old", "a"),
            at("terraform_data.net", "b"),
            "net",
            8,
            moves(NEW, OLD));
    assertEquals(List.of("update"), changes.changed().stream().map(c -> c.op()).toList());
    assertEquals(OLD, changes.changed().getFirst().movedFrom());
  }

  @Test
  void aPlannedMoveThatTheStateDoesNotShowStaysACreateAndADelete() {
    // The planned source is not in the previous state, so nothing moved.
    RunChanges changes =
        TofuRunChanges.between(
            at("terraform_data.old", "a"),
            at("terraform_data.net", "a"),
            "net",
            8,
            moves(NEW, "urn:tofu:net::terraform:terraform_data::terraform_data.other"));
    assertEquals(List.of("create", "delete"), changes.changed().stream().map(c -> c.op()).toList());
  }

  @Test
  void aResourceMovedToAnotherTypeIsOneMoveFromItsActualOldUrn() {
    // The plan names the old address with the new type; the state knows the type it had.
    RunChanges changes =
        TofuRunChanges.between(
            at("null_resource.old", "a"),
            at("terraform_data.net", "a"),
            "net",
            8,
            moves(NEW, "urn:tofu:net::terraform:terraform_data::null_resource.old"));
    assertEquals(1, changes.changed().size(), changes.toString());
    assertEquals(
        "urn:tofu:net::null:null_resource::null_resource.old",
        changes.changed().getFirst().movedFrom());
  }

  @Test
  void aMoveBetweenTypesMatchesTheWholeAddressOfAKeyedInstance() {
    String first = "2001:db8::1";
    String second = "2001:db9::1";
    String planned = "urn:tofu:net::terraform:terraform_data::";
    RunChanges changes =
        TofuRunChanges.between(
            keyed("null_resource", "old", first, second),
            keyed("terraform_data", "net", first, second),
            "net",
            8,
            moves(
                planned + "terraform_data.net[\"" + first + "\"]",
                planned + "null_resource.old[\"" + first + "\"]",
                planned + "terraform_data.net[\"" + second + "\"]",
                planned + "null_resource.old[\"" + second + "\"]"));
    assertEquals(
        List.of(
            "urn:tofu:net::null:null_resource::null_resource.old[\"" + first + "\"]",
            "urn:tofu:net::null:null_resource::null_resource.old[\"" + second + "\"]"),
        changes.changed().stream().map(c -> c.movedFrom()).toList(),
        changes.toString());
  }

  private static final String PLANNED = "urn:tofu:net::terraform:terraform_data::";

  // Pairs of a URN and the URN it moved from.
  private static Map<String, TofuRunChanges.Planned> moves(String... pairs) {
    Map<String, TofuRunChanges.Planned> plan = new HashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      plan.put(pairs[i], new TofuRunChanges.Planned(ChangeReport.Op.MOVE, pairs[i + 1], Set.of()));
    }
    return plan;
  }

  private static Map<String, TofuRunChanges.Planned> forgets(String... urns) {
    var forgotten = new TofuRunChanges.Planned(ChangeReport.Op.DISCARD, null, null);
    return Arrays.stream(urns).collect(Collectors.toMap(urn -> urn, urn -> forgotten));
  }

  private static Map<String, String> ops(RunChanges changes) {
    return changes.changed().stream()
        .collect(Collectors.toMap(RunChanges.ResourceChange::urn, RunChanges.ResourceChange::op));
  }

  @Test
  void aResourceTheAppliedPlanForgotIsADiscardNextToARealDelete() {
    RunChanges changes =
        TofuRunChanges.between(
            keyed("terraform_data", "old", "a", "b"),
            at("terraform_data.net", "a"),
            "net",
            8,
            forgets(PLANNED + "terraform_data.old[\"a\"]"));
    assertEquals(
        Map.of(
            NEW,
            "create",
            PLANNED + "terraform_data.old[\"a\"]",
            "discard",
            PLANNED + "terraform_data.old[\"b\"]",
            "delete"),
        ops(changes));
  }

  @Test
  void aForgetNamingTheNewTypeMatchesTheOldStateByAddress() {
    RunChanges changes =
        TofuRunChanges.between(
            at("null_resource.old", "a"),
            at("terraform_data.net", "a"),
            "net",
            8,
            forgets(PLANNED + "null_resource.old"));
    assertEquals(
        Map.of(NEW, "create", "urn:tofu:net::null:null_resource::null_resource.old", "discard"),
        ops(changes));
  }

  @Test
  void aMissingResourceIsADeleteWithoutAPlanOrWhenThePlanForgotAnother() {
    Map<String, String> expected = Map.of(NEW, "create", OLD, "delete");
    RunChanges withoutPlan =
        TofuRunChanges.between(
            at("terraform_data.old", "a"), at("terraform_data.net", "a"), "net", 8);
    RunChanges otherForget =
        TofuRunChanges.between(
            at("terraform_data.old", "a"),
            at("terraform_data.net", "a"),
            "net",
            8,
            forgets(PLANNED + "terraform_data.other"));
    assertEquals(expected, ops(withoutPlan));
    assertEquals(expected, ops(otherForget));
  }

  private record Case(
      String name,
      Optional<TofuStateDocument> before,
      Optional<TofuStateDocument> after,
      Map<String, TofuRunChanges.Planned> plan,
      Map<String, String> ops,
      int unchanged) {}

  private static Map<String, TofuRunChanges.Planned> planned(ChangeReport.Op op) {
    return Map.of(NEW, new TofuRunChanges.Planned(op, null, Set.of("input")));
  }

  // The state is the evidence: a planned action shows only when the state carries its effect.
  @Test
  void aPlannedActionShowsOnlyWhenTheStateShowsItsEffect() {
    Optional<TofuStateDocument> none = Optional.empty();
    List<Case> cases =
        List.of(
            new Case(
                "create", none, at("terraform_data.net", "a"), Map.of(), Map.of(NEW, "create"), 0),
            new Case(
                "update",
                at("terraform_data.net", "a"),
                at("terraform_data.net", "b"),
                Map.of(),
                Map.of(NEW, "update"),
                0),
            new Case(
                "delete", at("terraform_data.net", "a"), none, Map.of(), Map.of(NEW, "delete"), 0),
            new Case(
                "replace",
                at("terraform_data.net", "a"),
                at("terraform_data.net", "b"),
                planned(ChangeReport.Op.REPLACE),
                Map.of(NEW, "replace"),
                0),
            new Case(
                "replace that changed nothing yet",
                at("terraform_data.net", "a"),
                at("terraform_data.net", "a"),
                planned(ChangeReport.Op.REPLACE),
                Map.of(),
                1),
            new Case(
                "replace that only destroyed",
                at("terraform_data.net", "a"),
                none,
                planned(ChangeReport.Op.REPLACE),
                Map.of(NEW, "delete"),
                0),
            new Case(
                "replace that only created",
                none,
                at("terraform_data.net", "b"),
                planned(ChangeReport.Op.REPLACE),
                Map.of(NEW, "create"),
                0),
            new Case(
                "import",
                none,
                at("terraform_data.net", "a"),
                planned(ChangeReport.Op.IMPORT),
                Map.of(NEW, "import"),
                0),
            new Case(
                "import not applied", none, none, planned(ChangeReport.Op.IMPORT), Map.of(), 0),
            new Case(
                "forget",
                at("terraform_data.net", "a"),
                none,
                planned(ChangeReport.Op.DISCARD),
                Map.of(NEW, "discard"),
                0),
            new Case(
                "forget not applied",
                at("terraform_data.net", "a"),
                at("terraform_data.net", "a"),
                planned(ChangeReport.Op.DISCARD),
                Map.of(),
                1),
            new Case(
                "move",
                at("terraform_data.old", "a"),
                at("terraform_data.net", "a"),
                moves(NEW, OLD),
                Map.of(NEW, "move"),
                0),
            new Case(
                "move with an update",
                at("terraform_data.old", "a"),
                at("terraform_data.net", "b"),
                moves(NEW, OLD),
                Map.of(NEW, "update"),
                0));
    List<Executable> checks = new ArrayList<>();
    for (Case c : cases) {
      RunChanges changes = TofuRunChanges.between(c.before(), c.after(), "net", 8, c.plan());
      checks.add(() -> assertEquals(c.ops(), ops(changes), c.name()));
      checks.add(() -> assertEquals(c.unchanged(), changes.unchanged().size(), c.name()));
      for (RunChanges.ResourceChange row : changes.unchanged()) {
        checks.add(() -> assertEquals(List.of(), row.replaceReasons(), c.name()));
      }
    }
    assertAll(checks);
  }

  @Test
  void aReplacedResourceNamesTheAttributesThatForcedItAndMarksThemInTheDiff() {
    RunChanges changes =
        TofuRunChanges.between(
            at("terraform_data.net", "a"),
            at("terraform_data.net", "b"),
            "net",
            8,
            planned(ChangeReport.Op.REPLACE));
    RunChanges.ResourceChange replaced = changes.changed().getFirst();
    assertEquals(List.of("input"), replaced.replaceReasons());
    assertEquals(
        Map.of("input", "update-replace"),
        replaced.properties().stream()
            .filter(p -> p.path().equals("input"))
            .collect(Collectors.toMap(p -> p.path(), p -> p.kind())),
        changes.toString());
  }

  @Test
  void onlyTopLevelAttributesAreNamedAsForcingTheReplacement() throws Exception {
    var diff =
        new ObjectMapper()
            .readTree(
                """
                {"input": {"diffKind": "update-replace"},
                 "nic[0].subnet": {"diffKind": "update-replace"},
                 "nic.subnet": {"diffKind": "update-replace"},
                 "size": {"diffKind": "update"}}
                """);
    assertEquals(Set.of("input"), TofuWorkspaceRules.replacing(diff));
  }
}
