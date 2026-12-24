package app.statedb.persistence.report;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.report.ChangeReport.DiffKind;
import app.statedb.persistence.report.ChangeReport.Op;
import app.statedb.persistence.tofu.TofuStateDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Converts Pulumi engine events into the one change-set model used by every presentation surface.
 *
 * <p>Pure: callers supply an already-consistent event stream from {@code UpdateEventReader}. No
 * renderer is allowed to reinterpret raw step metadata independently.
 */
@ApplicationScoped
public class RunChangeDeriver {

  private static final List<String> STEP_KINDS =
      List.of("resourcePre", "resOutputs", "resOpFailed");

  public RunChanges derive(
      List<StoredEvent> events, int maxSecretScanDepth, boolean standaloneRefresh) {
    Map<String, StepRow> steps = new LinkedHashMap<>();
    JsonNode stackMetadata = null;
    List<StoredEvent> ordered = new ArrayList<>(events == null ? List.of() : events);
    ordered.sort(Comparator.comparingInt(StoredEvent::sequence));

    for (StoredEvent event : ordered) {
      if (!STEP_KINDS.contains(event.kind()) || event.payload() == null) {
        continue;
      }
      JsonNode metadata = event.payload().path(event.kind() + "Event").path("metadata");
      if (metadata.isObject()) {
        String type = textOrNull(metadata.path("type"));
        // A Terraform plan's workspace entry carries only its outputs.
        if (!TofuStateDocument.ROOT_TYPE.equals(type)) {
          accept(steps, event.sequence(), metadata, standaloneRefresh);
        }
        if ("resOutputs".equals(event.kind())
            && ("pulumi:pulumi:Stack".equals(type) || TofuStateDocument.ROOT_TYPE.equals(type))) {
          stackMetadata = metadata;
        }
      }
    }

    List<RunChanges.ResourceChange> changed = new ArrayList<>();
    List<RunChanges.ResourceChange> unchanged = new ArrayList<>();
    List<RunChanges.ResourceChange> activity = new ArrayList<>();
    for (StepRow row : steps.values()) {
      RunChanges.ResourceChange change = build(row, maxSecretScanDepth);
      if (row.op.isChange() && (row.op != Op.REFRESH || !change.properties().isEmpty())) {
        changed.add(change);
      } else if (row.op == Op.SAME) {
        unchanged.add(change);
      } else {
        activity.add(change);
      }
    }
    StepRow stackRow =
        stackMetadata == null ? null : steps.get(textOrEmpty(stackMetadata.path("urn")));
    List<String> stackHidden =
        stackRow != null
            ? stackRow.hidden
            : stackMetadata == null ? List.of() : hiddenPaths(stackMetadata);
    return new RunChanges(
        changed,
        unchanged,
        activity,
        outputChanges(stackMetadata, stackHidden, maxSecretScanDepth));
  }

  // A stack output is a property of the stack resource, so its hidden paths start at its key.
  private static JsonNode maskHidden(JsonNode value, String key, List<String> hidden) {
    if (value == null) {
      return value;
    }
    for (String path : hidden) {
      PropertyPath hiddenPath = PropertyPath.parse(path);
      if (hiddenPath == null) {
        continue;
      }
      List<Object> segments = hiddenPath.segments();
      Object first = segments.getFirst();
      if (!"*".equals(first) && !key.equals(first)) {
        continue;
      }
      if (segments.size() == 1) {
        return TextNode.valueOf("[secret]");
      }
      maskBelow(value, segments.subList(1, segments.size()));
    }
    return value;
  }

  private static List<RunChanges.OutputChange> outputChanges(
      JsonNode metadata, List<String> hidden, int maxSecretScanDepth) {
    if (metadata == null) {
      return List.of();
    }
    JsonNode oldOutputs = metadata.path("old").path("outputs");
    JsonNode newOutputs = metadata.path("new").path("outputs");
    // A secret wrapper where the map belongs has no keys to list or compare.
    if (SecretSentinel.isSecret(oldOutputs) || SecretSentinel.isSecret(newOutputs)) {
      return List.of();
    }
    JsonNode declared = metadata.path("outputDiffs");
    boolean hadPriorOutputs = oldOutputs.isObject() && !oldOutputs.isEmpty();
    Set<String> keys = new TreeSet<>();
    if (oldOutputs.isObject()) {
      oldOutputs.fieldNames().forEachRemaining(keys::add);
    }
    if (newOutputs.isObject()) {
      newOutputs.fieldNames().forEachRemaining(keys::add);
    }
    List<RunChanges.OutputChange> outputs = new ArrayList<>();
    for (String key : keys) {
      JsonNode before = oldOutputs.get(key);
      JsonNode after = newOutputs.get(key);
      String kind;
      if (declared.path(key).isTextual()) {
        // A plan states each output's action; masked values cannot show a sensitive change.
        kind = declared.path(key).asText();
      } else if (!hadPriorOutputs || java.util.Objects.equals(before, after)) {
        kind = "same";
      } else if (before == null) {
        kind = "add";
      } else if (after == null) {
        kind = "remove";
      } else {
        kind = "update";
      }
      outputs.add(
          new RunChanges.OutputChange(
              key,
              kind,
              before != null,
              maskHidden(SecretSentinel.redact(before, maxSecretScanDepth), key, hidden),
              after != null,
              maskHidden(SecretSentinel.redact(after, maxSecretScanDepth), key, hidden)));
    }
    return outputs;
  }

  private static void accept(
      Map<String, StepRow> steps, int sequence, JsonNode metadata, boolean standaloneRefresh) {
    String urn = textOrEmpty(metadata.path("urn"));
    if (urn.isEmpty()) {
      return;
    }
    Op rawOp = Op.fromWire(textOrNull(metadata.path("op")));
    Op op = rawOp.isReplacementSubstep() ? Op.REPLACE : rawOp;
    StepRow existing = steps.get(urn);
    JsonNode diff = hasDiffInfo(metadata) ? metadata : existing == null ? null : existing.diff;

    if (existing != null && existing.op == Op.REFRESH && op == Op.SAME) {
      // During preview/up --refresh, refresh is a preliminary phase and terminal `same` is the
      // program diff result. Preserve a drift diff as a change, or the no-diff refresh as activity.
      // A standalone refresh instead treats `same` as its terminal outcome.
      if (!standaloneRefresh || hasPropertyDiff(existing.diff)) {
        op = Op.REFRESH;
      }
    }
    // The engine names replacement keys on the replace and create-replacement steps only.
    Set<String> keys = new LinkedHashSet<>(existing == null ? Set.of() : existing.keys);
    metadata
        .path("keys")
        .forEach(
            key -> {
              if (key.isTextual()) {
                keys.add(key.asText());
              }
            });
    keys.addAll(forcingPaths(metadata.path("detailedDiff")));
    // A path hidden on any step of the resource stays hidden, whichever step carries the diff.
    List<String> hidden = new ArrayList<>(existing == null ? List.of() : existing.hidden);
    hidden.addAll(hiddenPaths(metadata));
    String movedFrom = textOrNull(metadata.path("movedFrom"));
    steps.put(
        urn,
        new StepRow(
            existing == null ? sequence : existing.sequence,
            urn,
            textOrEmpty(metadata.path("type")),
            op,
            diff == null ? metadata : diff,
            keys,
            hidden,
            movedFrom == null && existing != null ? existing.movedFrom : movedFrom));
  }

  private static RunChanges.ResourceChange build(StepRow row, int maxSecretScanDepth) {
    List<RunChanges.PropertyChange> properties =
        rawProperties(row.diff).stream()
            .filter(property -> !isHidden(property.path, row.hidden))
            .map(property -> property(row.diff, property, row.hidden, maxSecretScanDepth))
            .toList();
    return new RunChanges.ResourceChange(
        row.sequence,
        row.urn,
        row.type,
        resourceName(row.urn),
        row.op.wireValue(),
        properties,
        StatefulTypes.matches(row.type),
        row.op == Op.REPLACE ? replaceReasons(row) : List.of(),
        row.movedFrom);
  }

  /** The replacement keys the engine named, plus every path a step's diff marks as forcing one. */
  private static List<String> replaceReasons(StepRow row) {
    Set<String> reasons = new LinkedHashSet<>();
    for (String key : row.keys) {
      if (!key.isEmpty() && !isInternal(key) && !isHidden(key, row.hidden)) {
        reasons.add(key);
      }
    }
    return List.copyOf(reasons);
  }

  private static Set<String> forcingPaths(JsonNode detailed) {
    Set<String> paths = new TreeSet<>();
    if (detailed.isObject()) {
      detailed
          .fields()
          .forEachRemaining(
              entry -> {
                if (DiffKind.fromWire(textOrNull(entry.getValue().path("diffKind")))
                    .forcesReplacement()) {
                  paths.add(entry.getKey());
                }
              });
    }
    return paths;
  }

  private static RunChanges.PropertyChange property(
      JsonNode metadata, RawProperty property, List<String> hidden, int maxSecretScanDepth) {
    JsonNode oldState = metadata.path("old");
    JsonNode newState = metadata.path("new");
    JsonNode oldValues =
        !property.detailed || property.inputDiff
            ? oldState.path("inputs")
            : oldState.path("outputs");
    JsonNode newValues = newState.path("inputs");
    PropertyPath parsed = PropertyPath.parse(property.path);
    JsonNode before = parsed == null ? null : parsed.resolve(oldValues);
    JsonNode after = parsed == null ? null : parsed.resolve(newValues);
    boolean resolved = before != null || after != null;
    boolean secret =
        resolved
            ? SecretSentinel.containsSecret(before, maxSecretScanDepth)
                || SecretSentinel.containsSecret(after, maxSecretScanDepth)
            : SecretSentinel.containsSecret(oldState, maxSecretScanDepth)
                || SecretSentinel.containsSecret(newState, maxSecretScanDepth);
    // Redaction first: it copies, and a secret wrapper is gone before a hidden path can reach it.
    JsonNode shownBefore = SecretSentinel.redact(before, maxSecretScanDepth);
    JsonNode shownAfter = SecretSentinel.redact(after, maxSecretScanDepth);
    // A parent that changes as a whole carries its hidden children's values.
    if (parsed != null) {
      for (String path : hidden) {
        PropertyPath child = PropertyPath.parse(path);
        List<Object> rest = child == null ? null : child.below(parsed);
        if (rest != null) {
          boolean masked = maskBelow(shownBefore, rest) | maskBelow(shownAfter, rest);
          secret |= masked;
        }
      }
    }
    return new RunChanges.PropertyChange(
        property.path,
        property.kind.wireValue(),
        isInternal(property.path),
        secret,
        before != null,
        shownBefore,
        after != null,
        shownAfter);
  }

  // Masks the value at {@code rest} under {@code node} in place; only {@code *} takes every child.
  static boolean maskBelow(JsonNode node, List<Object> rest) {
    if (node == null || rest.isEmpty()) {
      return false;
    }
    if (SecretSentinel.OUTPUT_VALUE.equals(SecretSentinel.signatureOf(node))) {
      return maskBelow(node.get("value"), rest);
    }
    Object head = rest.getFirst();
    List<Object> tail = rest.subList(1, rest.size());
    boolean masked = false;
    if (node instanceof ObjectNode object && head instanceof String key) {
      if (!"*".equals(key)) {
        return object.has(key)
            && (tail.isEmpty() ? mask(object, key) : maskBelow(object.get(key), tail));
      }
      for (String name : names(object)) {
        masked |= tail.isEmpty() ? mask(object, name) : maskBelow(object.get(name), tail);
      }
    } else if (node instanceof ArrayNode array) {
      if (head instanceof Integer index) {
        return index >= 0
            && index < array.size()
            && (tail.isEmpty() ? mask(array, index) : maskBelow(array.get(index), tail));
      }
      if ("*".equals(head)) {
        for (int i = 0; i < array.size(); i++) {
          masked |= tail.isEmpty() ? mask(array, i) : maskBelow(array.get(i), tail);
        }
      }
    }
    return masked;
  }

  private static boolean mask(ObjectNode object, String name) {
    object.put(name, "[secret]");
    return true;
  }

  private static boolean mask(ArrayNode array, int index) {
    array.set(index, array.textNode("[secret]"));
    return true;
  }

  private static List<String> names(ObjectNode object) {
    List<String> all = new ArrayList<>();
    object.fieldNames().forEachRemaining(all::add);
    return all;
  }

  private static List<RawProperty> rawProperties(JsonNode metadata) {
    List<RawProperty> properties = new ArrayList<>();
    JsonNode detailed = metadata.path("detailedDiff");
    if (detailed.isObject()) {
      Iterator<Map.Entry<String, JsonNode>> fields = detailed.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> entry = fields.next();
        JsonNode value = entry.getValue();
        properties.add(
            new RawProperty(
                entry.getKey(),
                DiffKind.fromWire(textOrNull(value.path("diffKind"))),
                value.path("inputDiff").asBoolean(false),
                true));
      }
    } else {
      JsonNode coarse = metadata.path("diffs");
      if (coarse.isArray()) {
        for (JsonNode path : coarse) {
          properties.add(new RawProperty(path.asText(""), DiffKind.UNKNOWN, true, false));
        }
      } else {
        JsonNode oldInputs = metadata.path("old").path("inputs");
        JsonNode newInputs = metadata.path("new").path("inputs");
        Set<String> keys = new TreeSet<>();
        if (oldInputs.isObject()) {
          oldInputs.fieldNames().forEachRemaining(keys::add);
        }
        if (newInputs.isObject()) {
          newInputs.fieldNames().forEachRemaining(keys::add);
        }
        for (String key : keys) {
          if (!java.util.Objects.equals(oldInputs.get(key), newInputs.get(key))) {
            properties.add(new RawProperty(key, DiffKind.UNKNOWN, true, false));
          }
        }
      }
    }
    List<String> hidden = hiddenPaths(metadata);
    properties.removeIf(property -> property.path.isEmpty() || isHidden(property.path, hidden));
    properties.sort(Comparator.comparing(RawProperty::path));
    return properties;
  }

  static List<String> hiddenPaths(JsonNode metadata) {
    List<String> hidden = new ArrayList<>();
    for (String side : List.of("old", "new")) {
      JsonNode paths = metadata.path(side).path("hideDiffs");
      if (paths.isArray()) {
        for (JsonNode path : paths) {
          if (path.isTextual() && !path.asText().isEmpty()) {
            hidden.add(path.asText());
          }
        }
      }
    }
    return hidden;
  }

  private static boolean isHidden(String path, List<String> hidden) {
    PropertyPath parsed = PropertyPath.parse(path);
    return hidden.stream()
        .anyMatch(
            prefix ->
                path.equals(prefix)
                    || path.startsWith(prefix + ".")
                    || path.startsWith(prefix + "[")
                    || covers(prefix, parsed));
  }

  private static boolean covers(String prefix, PropertyPath path) {
    PropertyPath parsed = PropertyPath.parse(prefix);
    return parsed != null && path != null && parsed.covers(path);
  }

  private static boolean isInternal(String path) {
    for (String segment : path.split("[.\\[]")) {
      if (segment.startsWith("__")) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasDiffInfo(JsonNode metadata) {
    return metadata != null
        && (metadata.path("detailedDiff").isObject() || metadata.path("diffs").isArray());
  }

  private static boolean hasPropertyDiff(JsonNode metadata) {
    return metadata != null && !rawProperties(metadata).isEmpty();
  }

  /** The name after a URN's structural {@code ::} delimiters, which it may itself contain. */
  public static String resourceName(String urn) {
    int parts = urn.startsWith("urn:pulumi:") ? 4 : urn.startsWith("urn:tofu:") ? 3 : 0;
    String[] split = parts == 0 ? new String[0] : urn.split("::", parts);
    if (parts > 0 && split.length == parts) {
      return split[parts - 1];
    }
    int last = urn.lastIndexOf("::");
    return last < 0 ? urn : urn.substring(last + 2);
  }

  private static String textOrNull(JsonNode node) {
    return node != null && node.isTextual() ? node.asText() : null;
  }

  private static String textOrEmpty(JsonNode node) {
    String value = textOrNull(node);
    return value == null ? "" : value;
  }

  private record StepRow(
      int sequence,
      String urn,
      String type,
      Op op,
      JsonNode diff,
      Set<String> keys,
      List<String> hidden,
      String movedFrom) {}

  private record RawProperty(String path, DiffKind kind, boolean inputDiff, boolean detailed) {}
}
