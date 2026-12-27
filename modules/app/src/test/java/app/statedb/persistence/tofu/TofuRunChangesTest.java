package app.statedb.persistence.tofu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.report.RunChanges;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
}
