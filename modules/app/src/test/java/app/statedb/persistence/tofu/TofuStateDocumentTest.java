package app.statedb.persistence.tofu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.report.SecretSentinel;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

class TofuStateDocumentTest {

  private static final String STATE =
      """
      {
        "version": 4,
        "terraform_version": "1.9.0",
        "serial": 7,
        "lineage": "l",
        "outputs": {
          "url": {"value": "https://example.test", "type": "string"},
          "token": {"value": "s3cret", "type": "string", "sensitive": true}
        },
        "resources": [
          {
            "mode": "managed",
            "type": "aws_db_instance",
            "name": "main",
            "provider": "provider[\\"registry.terraform.io/hashicorp/aws\\"]",
            "instances": [{
              "attributes": {"id": "db-1", "password": "pw", "tags": {"env": "prod"}},
              "sensitive_attributes": [[{"type": "get_attr", "value": "password"}]]
            }]
          },
          {
            "module": "module.net.module.subnets",
            "mode": "managed",
            "type": "aws_subnet",
            "name": "this",
            "provider": "provider[\\"registry.terraform.io/hashicorp/aws\\"]",
            "instances": [
              {"index_key": 0, "attributes": {"id": "subnet-a"}},
              {"index_key": "b", "attributes": {"id": "subnet-b"}}
            ]
          },
          {
            "mode": "data",
            "type": "aws_ami",
            "name": "ubuntu",
            "provider": "provider[\\"registry.terraform.io/hashicorp/aws\\"]",
            "instances": [{"attributes": {"id": "ami-1"}}]
          }
        ]
      }
      """;

  @Test
  void withSerialChangesOnlyTheSerial() {
    // A float that Jackson would rewrite, and a nested serial that must stay.
    String state =
        "{\"version\": 4, \"outputs\": {\"x\": {\"value\": 1.50, \"serial\": 3}},"
            + " \"serial\": 12, \"lineage\": \"l\"}";
    byte[] rewritten =
        TofuStateDocument.withSerial(state.getBytes(StandardCharsets.UTF_8), 130).orElseThrow();
    assertEquals(
        state.replace("\"serial\": 12", "\"serial\": 130"),
        new String(rewritten, StandardCharsets.UTF_8));
    byte[] encrypted =
        "{\"serial\": 1, \"encrypted_data\": \"AAAA\"}".getBytes(StandardCharsets.UTF_8);
    assertTrue(TofuStateDocument.withSerial(encrypted, 2).isEmpty());
  }

  @Test
  void countsManagedInstancesOnly() {
    assertEquals(3, document().managedResourceCount());
  }

  @Test
  void consoleViewMasksSensitiveValuesAndNestsModules() {
    List<JsonNode> resources =
        StreamSupport.stream(document().consoleResources("prod").spliterator(), false).toList();

    JsonNode root = resources.get(0);
    assertEquals(TofuStateDocument.ROOT_TYPE, root.path("type").asText());
    assertEquals("https://example.test", root.path("outputs").path("url").asText());
    assertEquals(
        SecretSentinel.SECRET,
        root.path("outputs").path("token").path(SecretSentinel.SIG_KEY).asText());

    JsonNode db = byName(resources, "aws_db_instance.main");
    assertEquals("aws:aws_db_instance", db.path("type").asText());
    assertEquals("db-1", db.path("id").asText());
    assertEquals(
        SecretSentinel.SECRET,
        db.path("outputs").path("password").path(SecretSentinel.SIG_KEY).asText());
    assertEquals("prod", db.path("outputs").path("tags").path("env").asText());
    assertFalse(resources.toString().contains("\"pw\""));
    assertFalse(resources.toString().contains("s3cret"));

    JsonNode subnet = byName(resources, "module.net.module.subnets.aws_subnet.this[\"b\"]");
    JsonNode inner = byName(resources, "module.net.module.subnets");
    JsonNode outer = byName(resources, "module.net");
    assertEquals(inner.path("urn").asText(), subnet.path("parent").asText());
    assertEquals(outer.path("urn").asText(), inner.path("parent").asText());
    assertEquals(root.path("urn").asText(), outer.path("parent").asText());
    assertEquals(
        inner.path("urn").asText(),
        byName(resources, "module.net.module.subnets.aws_subnet.this[0]").path("parent").asText());

    assertEquals(
        "aws:data.aws_ami", byName(resources, "data.aws_ami.ubuntu").path("type").asText());
  }

  @Test
  void stateThatIsNotFormatFourHasNoDocument() {
    assertTrue(
        TofuStateDocument.parse("{\"encrypted_data\":\"x\"}".getBytes(StandardCharsets.UTF_8))
            .isEmpty());
    assertTrue(TofuStateDocument.parse("not json".getBytes(StandardCharsets.UTF_8)).isEmpty());
  }

  @Test
  void sensitiveWholeObjectsIdsAndBadIndexesStayMasked() {
    String state =
        """
        {
          "version": 4, "serial": 1, "lineage": "l", "outputs": {},
          "resources": [
            {
              "mode": "managed", "type": "tls_private_key", "name": "k", "provider": "p",
              "instances": [{
                "attributes": {"id": "key-material", "pem": "pem-material"},
                "sensitive_attributes": [[]]
              }]
            },
            {
              "mode": "managed", "type": "null_resource", "name": "n", "provider": "p",
              "instances": [{
                "attributes": {"id": "n-1", "list": ["a"]},
                "sensitive_attributes": [[
                  {"type": "get_attr", "value": "list"}, {"type": "index", "value": {"value": -1, "type": "number"}}
                ]]
              }]
            },
            {
              "mode": "managed", "type": "aws_instance", "name": "web", "provider": "p",
              "instances": [
                {"attributes": {"id": "i-new"}},
                {"deposed": "00000001", "attributes": {"id": "i-old"}}
              ]
            }
          ]
        }
        """;
    List<JsonNode> resources =
        StreamSupport.stream(
                TofuStateDocument.parse(state.getBytes(StandardCharsets.UTF_8))
                    .orElseThrow()
                    .consoleResources("prod")
                    .spliterator(),
                false)
            .toList();
    assertFalse(resources.toString().contains("key-material"));
    assertFalse(resources.toString().contains("pem-material"));
    JsonNode n = byName(resources, "null_resource.n");
    assertEquals("n-1", n.path("id").asText());
    assertEquals(
        SecretSentinel.SECRET,
        n.path("outputs").path("list").path(SecretSentinel.SIG_KEY).asText());
    assertEquals("i-new", byName(resources, "aws_instance.web").path("id").asText());
    assertEquals(
        "i-old", byName(resources, "aws_instance.web (deposed 00000001)").path("id").asText());
  }

  @Test
  void headerReadsSerialAndLineageFromAnyStateFormat() {
    assertEquals(
        new TofuStateDocument.Header(7, "l"),
        TofuStateDocument.header(STATE.getBytes(StandardCharsets.UTF_8)).orElseThrow());
    assertEquals(
        new TofuStateDocument.Header(2, "x"),
        TofuStateDocument.header(
                "{\"version\":3,\"serial\":2,\"lineage\":\"x\"}".getBytes(StandardCharsets.UTF_8))
            .orElseThrow());
    assertTrue(
        TofuStateDocument.header("{\"encrypted_data\":\"x\"}".getBytes(StandardCharsets.UTF_8))
            .isEmpty());
  }

  private static TofuStateDocument document() {
    return TofuStateDocument.parse(STATE.getBytes(StandardCharsets.UTF_8)).orElseThrow();
  }

  private static JsonNode byName(List<JsonNode> resources, String name) {
    return resources.stream()
        .filter(r -> r.path("urn").asText().endsWith("::" + name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no resource " + name + " in " + resources));
  }
}
