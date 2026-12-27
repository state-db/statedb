package app.statedb.persistence.tofu;

import app.statedb.persistence.report.ChangeReport.DiffKind;
import app.statedb.persistence.report.ChangeReport.Op;
import app.statedb.persistence.report.PropertyPath;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** A saved {@code show -json} plan, rendered as the engine events a Pulumi preview records. */
public final class TofuPlan {

  // Pulumi's unknown string sentinel; SecretSentinel#redact renders it as "[unknown]".
  static final String UNKNOWN = "04da6b54-80e4-46f7-96ec-b56ff0331ba9";

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final ObjectMapper CANONICAL = new ObjectMapper();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private final JsonNode root;

  private TofuPlan(JsonNode root) {
    this.root = root;
  }

  /** Parses plan JSON; empty when the body is not a JSON plan. */
  public static Optional<TofuPlan> parse(byte[] body) {
    try {
      JsonNode root = JSON.readTree(body);
      if (root == null
          || !root.isObject()
          || !root.path("format_version").isTextual()
          || !(root.path("resource_changes").isArray() || root.path("output_changes").isObject())) {
        return Optional.empty();
      }
      return Optional.of(new TofuPlan(root));
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  /** Parses the JSON of a refresh-only plan; empty when the body is not a JSON plan. */
  public static Optional<TofuPlan> parseRefreshOnly(byte[] body) {
    try {
      JsonNode root = JSON.readTree(body);
      if (root == null
          || !root.isObject()
          || !root.path("format_version").isTextual()
          || root.has("values")
          || root.path("errored").asBoolean(false)
          || !(root.path("resource_drift").isMissingNode() || root.path("resource_drift").isArray())
          || !(root.path("output_changes").isMissingNode()
              || root.path("output_changes").isObject())) {
        return Optional.empty();
      }
      return Optional.of(new TofuPlan(root));
    } catch (IOException e) {
      return Optional.empty();
    }
  }

  /** The CLI version that wrote the plan, or empty. */
  public String cliVersion() {
    return root.path("terraform_version").asText("");
  }

  /** Whether applying the plan would change anything: a resource, a move, or an output. */
  public boolean makesChanges() {
    for (JsonNode resource : root.path("resource_changes")) {
      if (op(resource.path("change")) != Op.SAME || resource.hasNonNull("previous_address")) {
        return true;
      }
    }
    for (JsonNode change : root.path("output_changes")) {
      if (!actions(change).equals(List.of("no-op"))) {
        return true;
      }
    }
    return false;
  }

  /** The plan's changes, unmasked and canonical, so two plans compare equal when alike. */
  public byte[] canonicalChanges() {
    ObjectNode changes = NODES.objectNode();
    ObjectNode resources = changes.putObject("resources");
    for (JsonNode resource : root.path("resource_changes")) {
      JsonNode change = resource.path("change");
      if (op(change) == Op.SAME && !resource.hasNonNull("previous_address")) {
        continue;
      }
      ObjectNode entry = resources.putObject(address(resource));
      entry.set("actions", change.path("actions"));
      JsonNode moved = resource.path("previous_address");
      entry.set("previous_address", moved.isMissingNode() ? NODES.nullNode() : moved);
      for (String field :
          List.of("before", "after", "after_unknown", "replace_paths", "importing")) {
        entry.set(field, change.path(field).isMissingNode() ? NODES.nullNode() : change.get(field));
      }
    }
    ObjectNode outputs = changes.putObject("outputs");
    root.path("output_changes")
        .fields()
        .forEachRemaining(
            entry -> {
              JsonNode change = entry.getValue();
              if (!actions(change).equals(List.of("no-op"))) {
                ObjectNode out = outputs.putObject(entry.getKey());
                out.set("actions", change.path("actions"));
                for (String field : List.of("before", "after", "after_unknown")) {
                  out.set(
                      field,
                      change.path(field).isMissingNode() ? NODES.nullNode() : change.get(field));
                }
              }
            });
    try {
      return CANONICAL.writeValueAsBytes(sorted(changes));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode sorted(JsonNode node) {
    if (node.isObject()) {
      ObjectNode copy = NODES.objectNode();
      List<String> keys = new ArrayList<>();
      node.fieldNames().forEachRemaining(keys::add);
      keys.sort(null);
      keys.forEach(key -> copy.set(key, sorted(node.get(key))));
      return copy;
    }
    if (node.isArray()) {
      ArrayNode copy = NODES.arrayNode();
      node.forEach(child -> copy.add(sorted(child)));
      return copy;
    }
    return node;
  }

  /** The events for workspace {@code workspace}: one step per resource, outputs, and a summary. */
  public List<ObjectNode> events(String workspace) {
    return events(workspace, "resource_changes");
  }

  /** The events of a refresh-only plan: drifted resources, outputs, and a summary. */
  public List<ObjectNode> driftEvents(String workspace) {
    return events(workspace, "resource_drift");
  }

  /** Resources a refresh-only plan found changed outside the CLI. */
  public int driftedResources() {
    int drifted = 0;
    for (JsonNode resource : root.path("resource_drift")) {
      if (op(resource.path("change")) != Op.SAME) {
        drifted++;
      }
    }
    return drifted;
  }

  /** Root module outputs whose value the plan changes. */
  public int changedOutputs() {
    int changed = 0;
    for (JsonNode change : root.path("output_changes")) {
      List<String> actions = actions(change);
      if (!actions.isEmpty() && !actions.equals(List.of("no-op"))) {
        changed++;
      }
    }
    return changed;
  }

  private List<ObjectNode> events(String workspace, String section) {
    List<ObjectNode> events = new ArrayList<>();
    Map<Op, Integer> counts = new EnumMap<>(Op.class);
    for (JsonNode resource : root.path(section)) {
      JsonNode change = resource.path("change");
      Op op = op(change);
      // Drift is what changed outside the CLI; a move is a plan's.
      boolean moved = section.equals("resource_changes") && resource.hasNonNull("previous_address");
      // A resource that only moves is not unchanged: its address is.
      if (moved && op == Op.SAME) {
        op = Op.MOVE;
      }
      counts.merge(op, 1, Integer::sum);
      ObjectNode metadata = NODES.objectNode();
      metadata.put("op", op.wireValue());
      metadata.put("urn", TofuStateDocument.urn(workspace, type(resource), address(resource)));
      if (moved) {
        metadata.put(
            "movedFrom",
            TofuStateDocument.urn(
                workspace, type(resource), resource.path("previous_address").asText()));
      }
      metadata.put("type", type(resource));
      JsonNode beforeSensitive = change.get("before_sensitive");
      JsonNode afterSensitive = change.get("after_sensitive");
      JsonNode before =
          mask(change.get("before"), beforeSensitive, afterSensitive, NODES.booleanNode(false));
      JsonNode after =
          mask(change.get("after"), afterSensitive, beforeSensitive, change.get("after_unknown"));
      // An unchanged resource is listed by name only; its values would only fill the event store.
      metadata
          .putObject("old")
          .set("inputs", op == Op.SAME ? NODES.objectNode() : objectOrEmpty(before));
      metadata
          .putObject("new")
          .set("inputs", op == Op.SAME ? NODES.objectNode() : objectOrEmpty(after));
      metadata.set("detailedDiff", detailedDiff(op, change));
      events.add(event(events.size() + 1, "resourcePreEvent", metadata));
    }

    JsonNode outputs = root.path("output_changes");
    if (outputs.isObject() && !outputs.isEmpty()) {
      ObjectNode metadata = NODES.objectNode();
      metadata.put("op", Op.SAME.wireValue());
      metadata.put("urn", TofuStateDocument.urn(workspace, TofuStateDocument.ROOT_TYPE, workspace));
      metadata.put("type", TofuStateDocument.ROOT_TYPE);
      ObjectNode old = metadata.putObject("old").putObject("outputs");
      ObjectNode next = metadata.putObject("new").putObject("outputs");
      ObjectNode kinds = metadata.putObject("outputDiffs");
      outputs
          .fields()
          .forEachRemaining(
              entry -> {
                JsonNode change = entry.getValue();
                List<String> actions = actions(change);
                if (!actions.contains("create")) {
                  old.set(
                      entry.getKey(),
                      mask(
                          change.get("before"),
                          change.get("before_sensitive"),
                          change.get("after_sensitive"),
                          NODES.booleanNode(false)));
                }
                if (!actions.contains("delete")) {
                  next.set(
                      entry.getKey(),
                      mask(
                          change.get("after"),
                          change.get("after_sensitive"),
                          change.get("before_sensitive"),
                          change.get("after_unknown")));
                }
                kinds.put(entry.getKey(), outputKind(actions));
              });
      events.add(event(events.size() + 1, "resOutputsEvent", metadata));
    }

    ObjectNode summary = NODES.objectNode();
    summary.put("result", "succeeded");
    ObjectNode changes = summary.putObject("resourceChanges");
    counts.forEach((op, count) -> changes.put(op.wireValue(), count));
    // Outputs are not resources, so a plan that only changes them would summarize as nothing.
    if (changedOutputs() > 0) {
      summary.put("outputChanges", changedOutputs());
    }
    events.add(event(events.size() + 1, "summaryEvent", summary));
    return events;
  }

  private static ObjectNode event(int sequence, String envelope, ObjectNode body) {
    ObjectNode event = NODES.objectNode();
    event.put("sequence", sequence);
    event.put("timestamp", 0);
    if (envelope.equals("summaryEvent")) {
      event.set(envelope, body);
    } else {
      ObjectNode wrapper = event.putObject(envelope);
      wrapper.set("metadata", body);
      wrapper.put("planning", true);
    }
    return event;
  }

  static Op op(JsonNode change) {
    List<String> actions = actions(change);
    boolean importing = change.path("importing").isObject();
    // OpenTofu can forget the old object while creating its replacement.
    if (actions.contains("create") && (actions.contains("delete") || actions.contains("forget"))) {
      return Op.REPLACE;
    }
    if (actions.equals(List.of("no-op")) || actions.isEmpty()) {
      return importing ? Op.IMPORT : Op.SAME;
    }
    return switch (actions.getFirst()) {
      case "create" -> Op.CREATE;
      case "read" -> Op.READ;
      case "delete" -> Op.DELETE;
      case "forget" -> Op.DISCARD;
      default -> importing ? Op.IMPORT : Op.UPDATE;
    };
  }

  private static List<String> actions(JsonNode change) {
    List<String> actions = new ArrayList<>();
    change.path("actions").forEach(action -> actions.add(action.asText()));
    return actions;
  }

  private static String outputKind(List<String> actions) {
    if (actions.contains("create")) {
      return "add";
    }
    if (actions.contains("delete")) {
      return "remove";
    }
    return actions.contains("update") ? "update" : "same";
  }

  /** The changed top-level attributes, found unmasked; only masked values go into the event. */
  private static ObjectNode detailedDiff(Op op, JsonNode change) {
    ObjectNode diff = NODES.objectNode();
    if (op != Op.CREATE && op != Op.UPDATE && op != Op.REPLACE && op != Op.IMPORT) {
      return diff;
    }
    JsonNode before = op == Op.CREATE ? NODES.nullNode() : change.path("before");
    JsonNode after = change.path("after");
    JsonNode unknown = change.path("after_unknown");
    Set<String> replacing = new LinkedHashSet<>();
    List<List<Object>> nested = new ArrayList<>();
    for (JsonNode path : change.path("replace_paths")) {
      List<Object> steps =
          visiblePrefix(
              pathSteps(path), change.get("before_sensitive"), change.get("after_sensitive"));
      if (steps.size() == 1 && steps.getFirst() instanceof String key) {
        replacing.add(key);
      } else if (steps.size() > 1 && steps.getFirst() instanceof String) {
        nested.add(steps);
      }
    }
    Set<String> keys = new LinkedHashSet<>();
    before.fieldNames().forEachRemaining(keys::add);
    after.fieldNames().forEachRemaining(keys::add);
    unknown.fieldNames().forEachRemaining(keys::add);
    for (String key : keys) {
      JsonNode old = present(before.get(key));
      JsonNode next = present(after.get(key));
      boolean unknownAfter = anyTrue(unknown.get(key));
      if (!unknownAfter && Objects.equals(old, next)) {
        continue;
      }
      DiffKind kind;
      if (old == null) {
        kind = replacing.contains(key) ? DiffKind.ADD_REPLACE : DiffKind.ADD;
      } else if (next == null && !unknownAfter) {
        kind = replacing.contains(key) ? DiffKind.DELETE_REPLACE : DiffKind.DELETE;
      } else {
        kind = replacing.contains(key) ? DiffKind.UPDATE_REPLACE : DiffKind.UPDATE;
      }
      ObjectNode entry = diff.putObject(key);
      entry.put("diffKind", kind.wireValue());
      entry.put("inputDiff", true);
    }
    // A nested attribute is named in full, so the reason is not just its top-level block.
    for (List<Object> steps : nested) {
      String path = PropertyPath.format(steps);
      if (diff.has(path)) {
        continue;
      }
      JsonNode old = present(at(before, steps));
      JsonNode next = present(at(after, steps));
      JsonNode unknownAt = at(unknown, steps);
      boolean unknownAfter = anyTrue(unknownAt);
      DiffKind kind =
          old == null
              ? DiffKind.ADD_REPLACE
              : next == null && !unknownAfter ? DiffKind.DELETE_REPLACE : DiffKind.UPDATE_REPLACE;
      ObjectNode entry = diff.putObject(path);
      entry.put("diffKind", kind.wireValue());
      entry.put("inputDiff", true);
    }
    return diff;
  }

  /** A {@code replace_paths} entry as attribute names (strings) and list indexes (integers). */
  private static List<Object> pathSteps(JsonNode path) {
    List<Object> steps = new ArrayList<>();
    if (!path.isArray()) {
      steps.add(path.asText());
      return steps;
    }
    for (JsonNode step : path) {
      steps.add(step.isIntegralNumber() ? (Object) step.asInt() : step.asText());
    }
    return steps;
  }

  /** {@code steps} cut at the first sensitive value, so a key inside a masked map is not named. */
  private static List<Object> visiblePrefix(
      List<Object> steps, JsonNode beforeSensitive, JsonNode afterSensitive) {
    if (steps.isEmpty()) {
      return steps;
    }
    if (isTrue(beforeSensitive) || isTrue(afterSensitive)) {
      return new ArrayList<>(steps.subList(0, 1));
    }
    for (int length = 1; length <= steps.size(); length++) {
      List<Object> prefix = steps.subList(0, length);
      if (isTrue(at(beforeSensitive, prefix)) || isTrue(at(afterSensitive, prefix))) {
        return new ArrayList<>(prefix);
      }
    }
    return steps;
  }

  private static boolean anyTrue(JsonNode marks) {
    if (marks == null) {
      return false;
    }
    if (marks.isBoolean()) {
      return marks.asBoolean();
    }
    for (JsonNode child : marks) {
      if (anyTrue(child)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isTrue(JsonNode node) {
    return node != null && node.isBoolean() && node.asBoolean();
  }

  private static JsonNode at(JsonNode root, List<Object> steps) {
    JsonNode current = root;
    for (Object step : steps) {
      if (current == null) {
        return null;
      }
      current = step instanceof Integer index ? current.get(index) : current.get((String) step);
    }
    return current;
  }

  // Terraform writes absent attributes as null; an empty list is a value.
  private static JsonNode present(JsonNode value) {
    return value == null || value.isNull() || value.isMissingNode() ? null : value;
  }

  /** Copies {@code value}, masking what either side's marks make sensitive and marking unknowns. */
  static JsonNode mask(
      JsonNode value, JsonNode sensitive, JsonNode otherSensitive, JsonNode unknown) {
    if (isTrue(sensitive) || (isTrue(otherSensitive) && value != null && !value.isNull())) {
      return TofuStateDocument.secret();
    }
    if (unknown != null && unknown.isBoolean() && unknown.asBoolean()) {
      return NODES.textNode(UNKNOWN);
    }
    if (value == null || value.isNull()) {
      // An unknown nested inside a null container still has to be shown.
      if (unknown != null && unknown.isContainerNode() && anyTrue(unknown)) {
        return mask(
            unknown.isArray() ? NODES.arrayNode() : NODES.objectNode(),
            sensitive,
            otherSensitive,
            unknown);
      }
      return value == null ? null : NODES.nullNode();
    }
    if (value.isObject()) {
      ObjectNode copy = NODES.objectNode();
      Set<String> keys = new LinkedHashSet<>();
      value.fieldNames().forEachRemaining(keys::add);
      if (unknown != null && unknown.isObject()) {
        unknown.fieldNames().forEachRemaining(keys::add);
      }
      for (String key : keys) {
        JsonNode masked =
            mask(
                value.get(key),
                sensitive == null ? null : sensitive.get(key),
                otherSensitive == null ? null : otherSensitive.get(key),
                unknown == null ? null : unknown.get(key));
        if (masked != null) {
          copy.set(key, masked);
        }
      }
      return copy;
    }
    if (value.isArray()) {
      // Elements shift and reorder between plans, so marks that differ do not line up.
      if (anyTrue(otherSensitive) && !Objects.equals(sensitive, otherSensitive)) {
        return TofuStateDocument.secret();
      }
      ArrayNode copy = NODES.arrayNode();
      int size = value.size();
      if (unknown != null && unknown.isArray()) {
        size = Math.max(size, unknown.size());
      }
      for (int i = 0; i < size; i++) {
        JsonNode masked =
            mask(
                value.get(i),
                sensitive == null ? null : sensitive.get(i),
                otherSensitive == null ? null : otherSensitive.get(i),
                unknown == null ? null : unknown.get(i));
        copy.add(masked == null ? NODES.nullNode() : masked);
      }
      return copy;
    }
    return value.deepCopy();
  }

  private static JsonNode objectOrEmpty(JsonNode node) {
    return node != null && node.isObject() ? node : NODES.objectNode();
  }

  /** {@code random:random_pet}, matching the console types of the workspace's state. */
  private static String type(JsonNode resource) {
    String provider = resource.path("provider_name").asText();
    String shortName =
        provider.isEmpty() ? "terraform" : provider.substring(provider.lastIndexOf('/') + 1);
    String prefix = "data".equals(resource.path("mode").asText()) ? "data." : "";
    return shortName + ":" + prefix + resource.path("type").asText();
  }

  private static String address(JsonNode resource) {
    String address = resource.path("address").asText();
    // A deposed object shares its address with the instance that replaced it.
    if (resource.path("deposed").isTextual()) {
      address += " (deposed " + resource.path("deposed").asText() + ")";
    }
    return address;
  }
}
