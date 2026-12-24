package app.statedb.persistence.tofu;

import app.statedb.persistence.report.SecretSentinel;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** A parsed Terraform/OpenTofu state file (format version 4). */
public final class TofuStateDocument {

  /** Console resource type of the synthetic root entry that carries root outputs. */
  public static final String ROOT_TYPE = "tofu:workspace";

  static final String MODULE_TYPE = "tofu:module";

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private final JsonNode root;

  private TofuStateDocument(JsonNode root) {
    this.root = root;
  }

  public static Optional<TofuStateDocument> parse(byte[] state) {
    return of(tree(state));
  }

  /** The JSON tree of a state file, or null when it is empty or not JSON. */
  public static JsonNode tree(byte[] state) {
    if (state == null || state.length == 0) {
      return null;
    }
    try {
      return JSON.readTree(state);
    } catch (IOException e) {
      return null;
    }
  }

  /** A document over an already parsed format-4 state, such as a {@link TofuRedactedState}. */
  public static Optional<TofuStateDocument> of(JsonNode root) {
    if (root == null || !root.isObject() || root.path("version").asInt() != 4) {
      return Optional.empty();
    }
    return Optional.of(new TofuStateDocument(root));
  }

  /** The serial and lineage a state file declares about itself. */
  public record Header(long serial, String lineage) {}

  /** The serial and lineage of any JSON state file that has them; encrypted state has none. */
  public static Optional<Header> header(byte[] state) {
    return header(tree(state));
  }

  /** {@link #header(byte[])} of an already parsed tree. */
  public static Optional<Header> header(JsonNode root) {
    if (root == null
        || !root.path("serial").canConvertToLong()
        || !root.path("lineage").isTextual()) {
      return Optional.empty();
    }
    return Optional.of(new Header(root.path("serial").asLong(), root.path("lineage").asText()));
  }

  /** The state format and Terraform version a state file declares; either may be null. */
  public record Declared(Integer format, String terraformVersion) {}

  /** The top-level {@code version} and {@code terraform_version} of a possibly cut-short file. */
  public static Declared declared(byte[] prefix) {
    Integer format = null;
    String terraformVersion = null;
    try (JsonParser parser = JSON.getFactory().createParser(prefix)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        return new Declared(null, null);
      }
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        String name = parser.currentName();
        JsonToken value = parser.nextToken();
        if (value == JsonToken.START_OBJECT || value == JsonToken.START_ARRAY) {
          break;
        }
        if ("version".equals(name) && value == JsonToken.VALUE_NUMBER_INT) {
          format = parser.getIntValue();
        } else if ("terraform_version".equals(name) && value == JsonToken.VALUE_STRING) {
          terraformVersion = parser.getText();
        }
      }
    } catch (IOException e) {
      // The prefix ends mid-token; what was read before it stands.
    }
    return new Declared(format, terraformVersion);
  }

  /** A copy of a format-4 state with its top-level {@code serial} replaced. */
  public static Optional<byte[]> withSerial(byte[] state, long serial) {
    if (parse(state).isEmpty()) {
      return Optional.empty();
    }
    try (JsonParser parser = JSON.getFactory().createParser(state)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        return Optional.empty();
      }
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        String name = parser.currentName();
        JsonToken value = parser.nextToken();
        if ("serial".equals(name) && value == JsonToken.VALUE_NUMBER_INT) {
          int start = (int) parser.currentTokenLocation().getByteOffset();
          int end = start + parser.getText().getBytes(StandardCharsets.UTF_8).length;
          byte[] replacement = Long.toString(serial).getBytes(StandardCharsets.UTF_8);
          byte[] out = new byte[state.length - (end - start) + replacement.length];
          System.arraycopy(state, 0, out, 0, start);
          System.arraycopy(replacement, 0, out, start, replacement.length);
          System.arraycopy(state, end, out, start + replacement.length, state.length - end);
          return Optional.of(out);
        }
        parser.skipChildren();
      }
      return Optional.empty();
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  public String terraformVersion() {
    return root.path("terraform_version").isTextual()
        ? root.path("terraform_version").asText()
        : null;
  }

  /** Managed resource instances, the count HCP Terraform and the console report. */
  public int managedResourceCount() {
    int count = 0;
    for (JsonNode resource : root.path("resources")) {
      if ("managed".equals(resource.path("mode").asText())) {
        count += resource.path("instances").size();
      }
    }
    return count;
  }

  /** Root module outputs in declaration order. */
  public Map<String, Output> outputs() {
    Map<String, Output> outputs = new LinkedHashMap<>();
    root.path("outputs")
        .properties()
        .forEach(
            entry ->
                outputs.put(
                    entry.getKey(),
                    new Output(
                        entry.getKey(),
                        entry.getValue().path("value"),
                        entry.getValue().get("type"),
                        entry.getValue().path("sensitive").asBoolean(false))));
    return outputs;
  }

  /** The root outputs by name, with the secret sentinel for each sensitive one. */
  public ObjectNode maskedOutputs() {
    ObjectNode masked = NODES.objectNode();
    outputs().values().forEach(o -> masked.set(o.name(), o.sensitive() ? secret() : o.value()));
    return masked;
  }

  /** Renders the state in the console's resource shape, with sensitive values masked. */
  public ArrayNode consoleResources(String workspaceName) {
    ArrayNode resources = NODES.arrayNode();
    String rootUrn = urn(workspaceName, ROOT_TYPE, workspaceName);

    ObjectNode rootEntry = resources.addObject();
    rootEntry.put("urn", rootUrn);
    rootEntry.put("type", ROOT_TYPE);
    rootEntry.put("custom", false);
    rootEntry.set("outputs", maskedOutputs());

    Set<String> modules = new LinkedHashSet<>();
    for (JsonNode resource : root.path("resources")) {
      String module = resource.path("module").asText("");
      addModules(resources, modules, workspaceName, rootUrn, module);
      String parent = module.isEmpty() ? rootUrn : urn(workspaceName, MODULE_TYPE, module);
      String type = consoleType(resource);
      for (JsonNode instance : resource.path("instances")) {
        String address = address(resource, instance);
        ObjectNode entry = resources.addObject();
        entry.put("urn", urn(workspaceName, type, address));
        entry.put("type", type);
        entry.put("custom", true);
        entry.put("parent", parent);
        entry.put("provider", resource.path("provider").asText());
        entry.put("mode", resource.path("mode").asText());
        JsonNode outputs =
            masked(instance.path("attributes"), instance.path("sensitive_attributes"));
        // Read from the masked copy, so a sensitive id stays masked.
        JsonNode id = outputs.path("id");
        if (id.isTextual()) {
          entry.put("id", id.asText());
        }
        entry.set("outputs", outputs);
      }
    }
    return resources;
  }

  /** The state with every sensitive attribute and output replaced by the secret sentinel. */
  public ObjectNode redacted() {
    ObjectNode copy = root.deepCopy();
    for (JsonNode resource : copy.path("resources")) {
      for (JsonNode instance : resource.path("instances")) {
        if (instance instanceof ObjectNode object) {
          object.set(
              "attributes", masked(object.path("attributes"), object.path("sensitive_attributes")));
        }
      }
    }
    for (JsonNode output : copy.path("outputs")) {
      if (output instanceof ObjectNode object && object.path("sensitive").asBoolean(false)) {
        object.set("value", secret());
      }
    }
    return copy;
  }

  /** Unmasked attributes by console URN, for comparing versions; never sent to a client. */
  Map<String, JsonNode> rawAttributes(String workspaceName) {
    Map<String, JsonNode> attributes = new LinkedHashMap<>();
    for (JsonNode resource : root.path("resources")) {
      String type = consoleType(resource);
      for (JsonNode instance : resource.path("instances")) {
        attributes.put(
            urn(workspaceName, type, address(resource, instance)), instance.path("attributes"));
      }
    }
    return attributes;
  }

  private static void addModules(
      ArrayNode resources, Set<String> seen, String workspace, String rootUrn, String module) {
    if (module.isEmpty() || seen.contains(module)) {
      return;
    }
    // "module.a.module.b" nests under "module.a"; index keys never contain ".module.".
    int split = module.lastIndexOf(".module.");
    String parentModule = split < 0 ? "" : module.substring(0, split);
    addModules(resources, seen, workspace, rootUrn, parentModule);
    seen.add(module);
    ObjectNode entry = resources.addObject();
    entry.put("urn", urn(workspace, MODULE_TYPE, module));
    entry.put("type", MODULE_TYPE);
    entry.put("custom", false);
    entry.put(
        "parent", parentModule.isEmpty() ? rootUrn : urn(workspace, MODULE_TYPE, parentModule));
  }

  static String urn(String workspace, String type, String name) {
    return "urn:tofu:" + workspace + "::" + type + "::" + name;
  }

  /** {@code aws:aws_s3_bucket}, so the console's provider column reads the provider name. */
  private static String consoleType(JsonNode resource) {
    String provider = resource.path("provider").asText();
    int close = provider.lastIndexOf("\"]");
    int slash = provider.lastIndexOf('/', close < 0 ? provider.length() : close);
    String shortName =
        slash >= 0 && close > slash ? provider.substring(slash + 1, close) : "terraform";
    String prefix = "data".equals(resource.path("mode").asText()) ? "data." : "";
    return shortName + ":" + prefix + resource.path("type").asText();
  }

  private static String address(JsonNode resource, JsonNode instance) {
    StringBuilder address = new StringBuilder();
    String module = resource.path("module").asText("");
    if (!module.isEmpty()) {
      address.append(module).append('.');
    }
    if ("data".equals(resource.path("mode").asText())) {
      address.append("data.");
    }
    address
        .append(resource.path("type").asText())
        .append('.')
        .append(resource.path("name").asText());
    JsonNode key = instance.get("index_key");
    if (key != null && key.isNumber()) {
      address.append('[').append(key.asText()).append(']');
    } else if (key != null && key.isTextual()) {
      address.append("[\"").append(key.asText()).append("\"]");
    }
    // A deposed object shares its address with the instance that replaced it.
    if (instance.path("deposed").isTextual()) {
      address.append(" (deposed ").append(instance.path("deposed").asText()).append(')');
    }
    return address.toString();
  }

  private static ObjectNode masked(JsonNode attributes, JsonNode sensitivePaths) {
    if (!attributes.isObject()) {
      return NODES.objectNode();
    }
    ObjectNode copy = attributes.deepCopy();
    for (JsonNode path : sensitivePaths) {
      if (path.isArray() && path.isEmpty()) {
        // An empty path marks the whole object sensitive.
        List.copyOf(copy.properties()).forEach(entry -> copy.set(entry.getKey(), secret()));
        return copy;
      }
      maskPath(copy, path);
    }
    return copy;
  }

  // A step that cannot be followed masks the whole top-level attribute.
  private static void maskPath(ObjectNode attributes, JsonNode path) {
    if (!path.isArray() || path.isEmpty()) {
      return;
    }
    String topLevel = path.get(0).path("value").asText(null);
    JsonNode container = attributes;
    for (int i = 0; i < path.size(); i++) {
      JsonNode step = path.get(i);
      boolean last = i == path.size() - 1;
      JsonNode key =
          "index".equals(step.path("type").asText())
              ? step.path("value").path("value")
              : step.path("value");
      if (container instanceof ObjectNode object && key.isTextual() && object.has(key.asText())) {
        if (last) {
          object.set(key.asText(), secret());
          return;
        }
        container = object.get(key.asText());
      } else if (container instanceof ArrayNode array
          && key.canConvertToInt()
          && key.asInt() >= 0
          && key.asInt() < array.size()) {
        if (last) {
          array.set(key.asInt(), secret());
          return;
        }
        container = array.get(key.asInt());
      } else {
        break;
      }
    }
    if (topLevel != null && attributes.has(topLevel)) {
      attributes.set(topLevel, secret());
    }
  }

  static ObjectNode secret() {
    ObjectNode node = NODES.objectNode();
    node.put(SecretSentinel.SIG_KEY, SecretSentinel.SECRET);
    return node;
  }

  /** A root module output; {@code type} is the cty type JSON HCP Terraform calls detailed-type. */
  public record Output(String name, JsonNode value, JsonNode type, boolean sensitive) {}
}
