package app.statedb.tofuapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Workspace settings for remote runs, which state-db does not store. */
final class TfeWorkspaceSettings {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private static final Map<String, JsonNode> FIXED = new LinkedHashMap<>();

  static {
    FIXED.put("execution-mode", NODES.textNode("local"));
    FIXED.put("operations", NODES.booleanNode(false));
    FIXED.put("auto-apply", NODES.booleanNode(false));
    FIXED.put("auto-apply-run-trigger", NODES.booleanNode(false));
    FIXED.put("allow-destroy-plan", NODES.booleanNode(true));
    FIXED.put("assessments-enabled", NODES.booleanNode(false));
    FIXED.put("file-triggers-enabled", NODES.booleanNode(true));
    // Readers are authorized by stack grants, not by a list of consumer workspaces.
    FIXED.put("global-remote-state", NODES.booleanNode(true));
    FIXED.put("queue-all-runs", NODES.booleanNode(true));
    FIXED.put("speculative-enabled", NODES.booleanNode(true));
    FIXED.put("structured-run-output-enabled", NODES.booleanNode(true));
    FIXED.put("hyok-enabled", NODES.booleanNode(false));
    FIXED.put("project-remote-state", NODES.booleanNode(false));
    FIXED.put("inherits-project-auto-destroy", NODES.booleanNode(true));
    FIXED.put("working-directory", NODES.textNode(""));
    FIXED.put("description", NODES.textNode(""));
    FIXED.put("trigger-prefixes", NODES.arrayNode());
    FIXED.put("trigger-patterns", NODES.arrayNode());
  }

  // Settings that have no fixed value to report; any value other than null is refused.
  private static final List<String> ABSENT =
      List.of(
          "vcs-repo",
          "agent-pool-id",
          "auto-destroy-at",
          "auto-destroy-activity-duration",
          "source-name",
          "source-url",
          "tag-names");

  private static final List<String> ABSENT_RELATIONSHIPS =
      List.of("agent-pool", "tag-bindings", "tags", "ssh-key");

  private TfeWorkspaceSettings() {}

  /** Adds the fixed settings to a workspace's attributes. */
  static void report(ObjectNode attributes) {
    FIXED.forEach((name, value) -> attributes.set(name, value.deepCopy()));
  }

  /** Refuses a create or update body that sets a remote-run setting state-db does not store. */
  static void check(JsonNode data) {
    JsonNode attributes = data.path("attributes");
    FIXED.forEach(
        (name, value) -> {
          JsonNode sent = attributes.path(name);
          if (!sent.isMissingNode() && !sent.isNull() && !sent.equals(value)) {
            throw refused(name, value);
          }
        });
    for (String name : ABSENT) {
      if (sent(attributes.path(name))) {
        throw refused(name, null);
      }
    }
    for (String name : ABSENT_RELATIONSHIPS) {
      if (sent(data.path("relationships").path(name).path("data"))) {
        throw refused(name, null);
      }
    }
  }

  /** Refuses a project create or update that sets what state-db does not store for projects. */
  static void checkProject(JsonNode data) {
    JsonNode attributes = data.path("attributes");
    for (String name : List.of("description", "auto-destroy-activity-duration")) {
      if (sent(attributes.path(name))) {
        throw JsonApi.failure(422, "unsupported project setting", name + " is not stored");
      }
    }
    if (sent(attributes.path("default-agent-pool-id"))
        || sent(data.path("relationships").path("default-agent-pool").path("data"))) {
      throw JsonApi.failure(422, "unsupported project setting", "agent pools are not supported");
    }
    JsonNode mode = attributes.path("default-execution-mode");
    if (sent(mode) && !mode.asText().equals("local")) {
      throw JsonApi.failure(
          422, "unsupported project setting", "default-execution-mode must be \"local\"");
    }
    if (sent(data.path("relationships").path("tag-bindings").path("data"))) {
      throw JsonApi.failure(422, "unsupported project setting", "tag-bindings are not supported");
    }
  }

  private static boolean sent(JsonNode value) {
    return !value.isMissingNode()
        && !value.isNull()
        && !(value.isContainerNode() && value.isEmpty())
        && !(value.isTextual() && value.asText().isEmpty());
  }

  private static RuntimeException refused(String name, JsonNode value) {
    String detail =
        value == null
            ? name + " is not supported: state-db stores state and runs no plans or applies"
            : name + " must be " + value + ": state-db stores state and runs no plans or applies";
    return JsonApi.failure(422, "unsupported workspace setting", detail);
  }
}
