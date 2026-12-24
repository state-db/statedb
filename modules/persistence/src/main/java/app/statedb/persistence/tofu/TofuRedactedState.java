package app.statedb.persistence.tofu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** The console's view of state statedb cannot read, such as OpenTofu encrypted state. */
public final class TofuRedactedState {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private TofuRedactedState() {}

  /** Redacts a {@code json-state-outputs} rendering. Empty when it is not a JSON object. */
  public static Optional<ObjectNode> fromOutputs(byte[] jsonStateOutputs) {
    return read(jsonStateOutputs)
        .map(
            outputs -> {
              ObjectNode document = document();
              document.set("outputs", redactOutputs(outputs));
              return document;
            });
  }

  /** Redacts a {@code json-state} rendering. */
  public static Optional<ObjectNode> fromJsonState(byte[] jsonState) {
    return read(jsonState)
        .filter(state -> state.path("format_version").isTextual())
        .map(
            state -> {
              ObjectNode document = document();
              if (state.path("terraform_version").isTextual()) {
                document.put("terraform_version", state.path("terraform_version").asText());
              }
              JsonNode values = state.path("values");
              if (values.path("outputs").isObject()) {
                document.set("outputs", redactOutputs(values.path("outputs")));
              }
              ArrayNode resources = document.putArray("resources");
              addResources(resources, values.path("root_module"));
              return document;
            });
  }

  /** {@code part}'s keys added to {@code base}, replacing any already there. */
  public static ObjectNode merge(JsonNode base, ObjectNode part) {
    ObjectNode merged = base instanceof ObjectNode object ? object.deepCopy() : document();
    merged.setAll(part);
    return merged;
  }

  /** Managed resource instances in a redacted document, or null when the count is unknown. */
  public static Integer resourceCount(JsonNode redacted) {
    if (redacted == null || !redacted.has("resources")) {
      return null;
    }
    return TofuStateDocument.of(redacted).map(TofuStateDocument::managedResourceCount).orElse(null);
  }

  private static ObjectNode document() {
    ObjectNode document = NODES.objectNode();
    document.put("version", 4);
    return document;
  }

  private static Optional<JsonNode> read(byte[] json) {
    if (json == null || json.length == 0) {
      return Optional.empty();
    }
    try {
      JsonNode node = JSON.readTree(json);
      return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  // Without a type, the API reports no detailed-type, so the CLI reads outputs from its state.
  private static ObjectNode redactOutputs(JsonNode outputs) {
    ObjectNode redacted = NODES.objectNode();
    outputs
        .properties()
        .forEach(
            entry -> {
              JsonNode output = entry.getValue();
              boolean sensitive = output.path("sensitive").asBoolean(false);
              ObjectNode copy = redacted.putObject(entry.getKey());
              copy.put("sensitive", sensitive);
              if (sensitive || !output.has("value")) {
                copy.putNull("value");
              } else {
                copy.set("value", output.get("value"));
              }
            });
    return redacted;
  }

  // One format-4 resource per rendered instance; the console lists instances either way.
  private static void addResources(ArrayNode resources, JsonNode module) {
    String moduleAddress = module.path("address").asText("");
    for (JsonNode resource : module.path("resources")) {
      ObjectNode entry = resources.addObject();
      if (!moduleAddress.isEmpty()) {
        entry.put("module", moduleAddress);
      }
      entry.put("mode", resource.path("mode").asText());
      entry.put("type", resource.path("type").asText());
      entry.put("name", resource.path("name").asText());
      entry.put("provider", "provider[\"" + resource.path("provider_name").asText() + "\"]");
      ObjectNode instance = entry.putArray("instances").addObject();
      if (resource.has("index")) {
        instance.set("index_key", resource.get("index"));
      }
      if (resource.path("deposed_key").isTextual()) {
        instance.put("deposed", resource.path("deposed_key").asText());
      }
      JsonNode values = resource.path("values");
      ObjectNode attributes = values.isObject() ? values.deepCopy() : NODES.objectNode();
      JsonNode sensitive = resource.path("sensitive_values");
      if (sensitive.isBoolean() && sensitive.asBoolean()) {
        List.copyOf(attributes.properties())
            .forEach(e -> attributes.set(e.getKey(), TofuStateDocument.secret()));
      } else {
        redact(attributes, sensitive);
      }
      instance.set("attributes", attributes);
      instance.putArray("sensitive_attributes");
    }
    for (JsonNode child : module.path("child_modules")) {
      addResources(resources, child);
    }
  }

  // sensitive_values mirrors the value, with true at each sensitive part.
  private static JsonNode redact(JsonNode value, JsonNode sensitive) {
    if (sensitive.isBoolean()) {
      return sensitive.asBoolean() ? TofuStateDocument.secret() : value;
    }
    if (value instanceof ObjectNode object && sensitive.isObject()) {
      sensitive
          .properties()
          .forEach(
              entry -> {
                if (object.has(entry.getKey())) {
                  object.set(entry.getKey(), redact(object.get(entry.getKey()), entry.getValue()));
                }
              });
    } else if (value instanceof ArrayNode array && sensitive.isArray()) {
      for (int i = 0; i < Math.min(array.size(), sensitive.size()); i++) {
        array.set(i, redact(array.get(i), sensitive.get(i)));
      }
    } else if (sensitive.isContainerNode() && !sensitive.isEmpty()) {
      // A mask that does not fit the value cannot say which part is sensitive.
      return TofuStateDocument.secret();
    }
    return value;
  }
}
