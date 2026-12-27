package app.statedb.persistence.tofu;

import app.statedb.persistence.report.ChangeReport;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.report.SecretSentinel;
import app.statedb.persistence.report.StatefulTypes;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/** The changes a Terraform run made, in the model the console renders for Pulumi runs. */
public final class TofuRunChanges {

  private TofuRunChanges() {}

  public static RunChanges between(
      Optional<TofuStateDocument> before,
      Optional<TofuStateDocument> after,
      String workspace,
      int maxSecretScanDepth) {
    Map<String, JsonNode> old = resources(before, workspace);
    Map<String, JsonNode> current = resources(after, workspace);
    Map<String, JsonNode> oldRaw = raw(before, workspace);
    Map<String, JsonNode> currentRaw = raw(after, workspace);
    List<RunChanges.ResourceChange> changed = new ArrayList<>();
    List<RunChanges.ResourceChange> unchanged = new ArrayList<>();
    int sequence = 0;
    for (Map.Entry<String, JsonNode> entry : current.entrySet()) {
      JsonNode previous = old.get(entry.getKey());
      JsonNode next = entry.getValue();
      List<RunChanges.PropertyChange> properties =
          properties(
              previous == null ? null : previous.path("outputs"),
              next.path("outputs"),
              oldRaw.get(entry.getKey()),
              currentRaw.get(entry.getKey()),
              maxSecretScanDepth);
      ChangeReport.Op op =
          previous == null
              ? ChangeReport.Op.CREATE
              : properties.isEmpty() ? ChangeReport.Op.SAME : ChangeReport.Op.UPDATE;
      RunChanges.ResourceChange change = change(sequence++, entry.getKey(), next, op, properties);
      (op == ChangeReport.Op.SAME ? unchanged : changed).add(change);
    }
    for (Map.Entry<String, JsonNode> entry : old.entrySet()) {
      if (!current.containsKey(entry.getKey())) {
        JsonNode previous = entry.getValue();
        changed.add(
            change(
                sequence++,
                entry.getKey(),
                previous,
                ChangeReport.Op.DELETE,
                properties(
                    previous.path("outputs"),
                    null,
                    oldRaw.get(entry.getKey()),
                    null,
                    maxSecretScanDepth)));
      }
    }
    return new RunChanges(
        changed,
        unchanged,
        List.of(),
        outputs(
            rootOutputs(before),
            rootOutputs(after),
            rawOutputs(before),
            rawOutputs(after),
            maxSecretScanDepth));
  }

  private static Map<String, JsonNode> resources(
      Optional<TofuStateDocument> document, String workspace) {
    Map<String, JsonNode> byUrn = new LinkedHashMap<>();
    document.ifPresent(
        d -> {
          for (JsonNode resource : d.consoleResources(workspace)) {
            if (resource.path("custom").asBoolean(false)) {
              byUrn.put(resource.path("urn").asText(), resource);
            }
          }
        });
    return byUrn;
  }

  private static Map<String, JsonNode> raw(Optional<TofuStateDocument> document, String workspace) {
    return document.map(d -> d.rawAttributes(workspace)).orElse(Map.of());
  }

  private static Map<String, JsonNode> rawOutputs(Optional<TofuStateDocument> document) {
    Map<String, JsonNode> values = new LinkedHashMap<>();
    document.ifPresent(d -> d.outputs().values().forEach(o -> values.put(o.name(), o.value())));
    return values;
  }

  private static JsonNode rootOutputs(Optional<TofuStateDocument> document) {
    return document.map(TofuStateDocument::maskedOutputs).orElse(null);
  }

  private static RunChanges.ResourceChange change(
      int sequence,
      String urn,
      JsonNode resource,
      ChangeReport.Op op,
      List<RunChanges.PropertyChange> properties) {
    String type = resource.path("type").asText();
    return new RunChanges.ResourceChange(
        sequence,
        urn,
        type,
        RunChangeDeriver.resourceName(urn),
        op.wireValue(),
        properties,
        StatefulTypes.matches(type),
        List.of());
  }

  // Raw values decide what changed, so a rotated secret shows; only masked values are returned.
  private static List<RunChanges.PropertyChange> properties(
      JsonNode before, JsonNode after, JsonNode rawBefore, JsonNode rawAfter, int maxDepth) {
    List<RunChanges.PropertyChange> properties = new ArrayList<>();
    for (String key : keys(before, after)) {
      JsonNode old = before == null ? null : before.get(key);
      JsonNode next = after == null ? null : after.get(key);
      if (Objects.equals(field(rawBefore, key), field(rawAfter, key))) {
        continue;
      }
      if (!sameMarks(old, next, maxDepth)) {
        old = old == null ? null : TofuStateDocument.secret();
        next = next == null ? null : TofuStateDocument.secret();
      }
      properties.add(
          new RunChanges.PropertyChange(
              key,
              diffKind(old, next).wireValue(),
              false,
              SecretSentinel.containsSecret(old, maxDepth)
                  || SecretSentinel.containsSecret(next, maxDepth),
              old != null,
              SecretSentinel.redact(old, maxDepth),
              next != null,
              SecretSentinel.redact(next, maxDepth)));
    }
    return properties;
  }

  private static List<RunChanges.OutputChange> outputs(
      JsonNode before,
      JsonNode after,
      Map<String, JsonNode> rawBefore,
      Map<String, JsonNode> rawAfter,
      int maxDepth) {
    List<RunChanges.OutputChange> outputs = new ArrayList<>();
    for (String key : keys(before, after)) {
      JsonNode old = before == null ? null : before.get(key);
      JsonNode next = after == null ? null : after.get(key);
      if (!sameMarks(old, next, maxDepth)) {
        old = old == null ? null : TofuStateDocument.secret();
        next = next == null ? null : TofuStateDocument.secret();
      }
      String kind =
          Objects.equals(rawBefore.get(key), rawAfter.get(key))
              ? "same"
              : old == null ? "add" : next == null ? "remove" : "update";
      outputs.add(
          new RunChanges.OutputChange(
              key,
              kind,
              old != null,
              SecretSentinel.redact(old, maxDepth),
              next != null,
              SecretSentinel.redact(next, maxDepth)));
    }
    return outputs;
  }

  // A value that is sensitive on one side only is the same secret, so neither side may show it.
  private static boolean sameMarks(JsonNode old, JsonNode next, int maxDepth) {
    if (old == null || next == null) {
      return true;
    }
    boolean[] beyondDepth = new boolean[1];
    TreeSet<String> before = markedPaths(old, "", maxDepth, new TreeSet<>(), beyondDepth);
    TreeSet<String> after = markedPaths(next, "", maxDepth, new TreeSet<>(), beyondDepth);
    return !beyondDepth[0] && before.equals(after);
  }

  // Each key and index is length-prefixed, so a key holding a separator names no other path.
  private static TreeSet<String> markedPaths(
      JsonNode node, String path, int depth, TreeSet<String> out, boolean[] beyondDepth) {
    if (SecretSentinel.isSecret(node)) {
      out.add(path);
    } else if (node.size() > 0 && depth <= 0) {
      beyondDepth[0] = true;
    } else if (node.isObject()) {
      node.fields()
          .forEachRemaining(
              e ->
                  markedPaths(
                      e.getValue(),
                      path + "/k" + e.getKey().length() + ":" + e.getKey(),
                      depth - 1,
                      out,
                      beyondDepth));
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        markedPaths(node.get(i), path + "/i" + i, depth - 1, out, beyondDepth);
      }
    }
    return out;
  }

  private static JsonNode field(JsonNode node, String key) {
    return node == null ? null : node.get(key);
  }

  private static ChangeReport.DiffKind diffKind(JsonNode old, JsonNode next) {
    if (old == null) {
      return ChangeReport.DiffKind.ADD;
    }
    return next == null ? ChangeReport.DiffKind.DELETE : ChangeReport.DiffKind.UPDATE;
  }

  private static TreeSet<String> keys(JsonNode before, JsonNode after) {
    TreeSet<String> keys = new TreeSet<>();
    if (before != null && before.isObject()) {
      before.fieldNames().forEachRemaining(keys::add);
    }
    if (after != null && after.isObject()) {
      after.fieldNames().forEachRemaining(keys::add);
    }
    return keys;
  }
}
