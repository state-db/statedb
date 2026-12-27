package app.statedb.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Terraform state documents and the workspace and state-version request bodies that carry them. */
public final class TerraformStates {

  public static final String LINEAGE = "0b8d8a4e-7e57-4b54-9f61-1c1d2e3f4a5b";

  private TerraformStates() {}

  public static byte[] state(int serial, String lineage) {
    return ("""
    {
      "version": 4,
      "terraform_version": "1.9.0",
      "serial": %d,
      "lineage": "%s",
      "outputs": {
        "endpoint": {"value": "https://example.test", "type": "string"},
        "password": {"value": "hunter2", "type": "string", "sensitive": true},
        "token": {"value": "swordfish", "type": "string", "sensitive": true}
      },
      "resources": [],
      "check_results": null
    }
    """)
        .formatted(serial, lineage)
        .getBytes(StandardCharsets.UTF_8);
  }

  public static Map<String, Object> stateVersion(int serial, String lineage, boolean force) {
    return stateVersion(state(serial, lineage), serial, lineage, force, Map.of());
  }

  /** A state-version request for {@code state}, with {@code extra} attributes beside its own. */
  public static Map<String, Object> stateVersion(
      byte[] state, int serial, String lineage, boolean force, Map<String, Object> extra) {
    Map<String, Object> attributes = new HashMap<>(extra);
    attributes.put("serial", serial);
    attributes.put("lineage", lineage);
    attributes.put("md5", md5(state));
    attributes.put("state", Base64.getEncoder().encodeToString(state));
    attributes.put("force", force);
    return Map.of("data", Map.of("type", "state-versions", "attributes", attributes));
  }

  public static Map<String, Object> workspace(String name) {
    return Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", name)));
  }

  public static Map<String, Object> project(String name) {
    return Map.of("data", Map.of("type", "projects", "attributes", Map.of("name", name)));
  }

  public static Map<String, Object> moveTo(String projectId) {
    return Map.of(
        "data",
        Map.of(
            "type",
            "workspaces",
            "relationships",
            Map.of("project", Map.of("data", Map.of("type", "projects", "id", projectId)))));
  }

  public static String md5(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
