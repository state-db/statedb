package app.statedb.persistence.tofu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.report.SecretSentinel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

class TofuRedactedStateTest {

  // The shape of `tofu show -json` (internal/command/jsonstate/state.go).
  private static final String JSON_STATE =
      """
      {
        "format_version": "1.0",
        "terraform_version": "1.9.0",
        "values": {
          "outputs": {
            "cidr": {"sensitive": false, "value": "10.0.0.0/16", "type": "string"},
            "password": {"sensitive": true, "value": "hunter2", "type": "string"}
          },
          "root_module": {
            "resources": [
              {
                "address": "aws_db_instance.main",
                "mode": "managed",
                "type": "aws_db_instance",
                "name": "main",
                "provider_name": "registry.opentofu.org/hashicorp/aws",
                "values": {
                  "id": "db-1",
                  "password": "pw-secret",
                  "tags": {"env": "prod", "owner": "tag-secret"},
                  "rules": ["open", "rule-secret"]
                },
                "sensitive_values": {"password": true, "tags": {"owner": true}, "rules": [false, true]}
              },
              {
                "address": "aws_instance.web",
                "mode": "managed",
                "type": "aws_instance",
                "name": "web",
                "provider_name": "registry.opentofu.org/hashicorp/aws",
                "deposed_key": "00000001",
                "values": {"id": "i-old"},
                "sensitive_values": {}
              }
            ],
            "child_modules": [
              {
                "address": "module.net",
                "resources": [
                  {
                    "address": "module.net.aws_subnet.this[0]",
                    "mode": "managed",
                    "type": "aws_subnet",
                    "name": "this",
                    "index": 0,
                    "provider_name": "registry.opentofu.org/hashicorp/aws",
                    "values": {"id": "subnet-a"},
                    "sensitive_values": {}
                  },
                  {
                    "address": "module.net.data.aws_ami.ubuntu",
                    "mode": "data",
                    "type": "aws_ami",
                    "name": "ubuntu",
                    "provider_name": "registry.opentofu.org/hashicorp/aws",
                    "values": {"id": "ami-1", "key": "whole-secret"},
                    "sensitive_values": true
                  }
                ]
              }
            ]
          }
        }
      }
      """;

  private static final String OUTPUTS =
      """
      {
        "cidr": {"sensitive": false, "value": "10.0.0.0/16", "type": "string"},
        "password": {"sensitive": true, "value": "hunter2", "type": "string"}
      }
      """;

  @Test
  void sensitiveValuesAreRemovedBeforeStorage() {
    ObjectNode redacted = TofuRedactedState.fromJsonState(bytes(JSON_STATE)).orElseThrow();
    String stored = redacted.toString();
    for (String secret : List.of("hunter2", "pw-secret", "tag-secret", "rule-secret", "whole")) {
      assertFalse(stored.contains(secret), secret);
    }
    assertTrue(stored.contains("10.0.0.0/16"));
    assertTrue(stored.contains("prod"));
    assertTrue(stored.contains("open"));

    ObjectNode outputs = TofuRedactedState.fromOutputs(bytes(OUTPUTS)).orElseThrow();
    assertFalse(outputs.toString().contains("hunter2"));
    assertTrue(outputs.path("outputs").path("password").path("value").isNull());
    assertEquals("10.0.0.0/16", outputs.path("outputs").path("cidr").path("value").asText());
  }

  @Test
  void theConsoleReadsARedactedRenderingLikeState() {
    TofuStateDocument document =
        TofuStateDocument.of(TofuRedactedState.fromJsonState(bytes(JSON_STATE)).orElseThrow())
            .orElseThrow();
    assertEquals(3, document.managedResourceCount());
    assertEquals("1.9.0", document.terraformVersion());

    JsonNode resources = document.consoleResources("vault");
    List<String> urns =
        StreamSupport.stream(resources.spliterator(), false)
            .map(r -> r.path("urn").asText())
            .toList();
    assertEquals(
        List.of(
            "urn:tofu:vault::tofu:workspace::vault",
            "urn:tofu:vault::aws:aws_db_instance::aws_db_instance.main",
            "urn:tofu:vault::aws:aws_instance::aws_instance.web (deposed 00000001)",
            "urn:tofu:vault::tofu:module::module.net",
            "urn:tofu:vault::aws:aws_subnet::module.net.aws_subnet.this[0]",
            "urn:tofu:vault::aws:data.aws_ami::module.net.data.aws_ami.ubuntu"),
        urns);
    JsonNode db = resources.get(1).path("outputs");
    assertEquals(SecretSentinel.SECRET, db.path("password").path(SecretSentinel.SIG_KEY).asText());
    assertEquals(
        SecretSentinel.SECRET, db.path("tags").path("owner").path(SecretSentinel.SIG_KEY).asText());
    assertEquals("prod", db.path("tags").path("env").asText());
    assertEquals("open", db.path("rules").get(0).asText());
    JsonNode ami = resources.get(5).path("outputs");
    assertEquals(SecretSentinel.SECRET, ami.path("id").path(SecretSentinel.SIG_KEY).asText());
    JsonNode rootOutputs = resources.get(0).path("outputs");
    assertEquals("10.0.0.0/16", rootOutputs.path("cidr").asText());
    assertEquals(
        SecretSentinel.SECRET, rootOutputs.path("password").path(SecretSentinel.SIG_KEY).asText());
  }

  @Test
  void resourcesAreCountedOnlyFromTheFullRendering() {
    ObjectNode outputs = TofuRedactedState.fromOutputs(bytes(OUTPUTS)).orElseThrow();
    assertNull(TofuRedactedState.resourceCount(outputs));
    assertNull(TofuRedactedState.resourceCount(null));

    ObjectNode merged =
        TofuRedactedState.merge(
            outputs, TofuRedactedState.fromJsonState(bytes(JSON_STATE)).orElseThrow());
    assertEquals(3, TofuRedactedState.resourceCount(merged));

    // An empty state renders without values: no resources, and a known count of zero.
    ObjectNode empty =
        TofuRedactedState.fromJsonState(bytes("{\"format_version\":\"1.0\"}")).orElseThrow();
    assertEquals(0, TofuRedactedState.resourceCount(TofuRedactedState.merge(outputs, empty)));
    assertEquals(
        "10.0.0.0/16",
        TofuRedactedState.merge(outputs, empty)
            .path("outputs")
            .path("cidr")
            .path("value")
            .asText());
  }

  @Test
  void aMaskThatDoesNotFitItsValueMasksTheValue() {
    String rendering =
        """
        {"format_version": "1.0", "values": {"root_module": {"resources": [{
          "address": "x.y", "mode": "managed", "type": "x", "name": "y",
          "provider_name": "registry.opentofu.org/hashicorp/x",
          "values": {"tags": "flat-secret", "name": "kept"},
          "sensitive_values": {"tags": {"owner": true}}
        }]}}}
        """;
    ObjectNode redacted = TofuRedactedState.fromJsonState(bytes(rendering)).orElseThrow();
    assertFalse(redacted.toString().contains("flat-secret"));
    assertTrue(redacted.toString().contains("kept"));
  }

  @Test
  void malformedRenderingsAreDropped() {
    assertTrue(TofuRedactedState.fromJsonState(bytes("not json")).isEmpty());
    assertTrue(TofuRedactedState.fromJsonState(bytes("[]")).isEmpty());
    assertTrue(TofuRedactedState.fromJsonState(bytes("{}")).isEmpty());
    assertTrue(TofuRedactedState.fromOutputs(new byte[0]).isEmpty());
    assertTrue(TofuRedactedState.fromOutputs(null).isEmpty());
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
