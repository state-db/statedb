package app.statedb.persistence.tofu;

import app.statedb.persistence.report.ChangeReport;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.report.SecretSentinel;
import app.statedb.persistence.report.StatefulTypes;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** The changes a Terraform run made, in the model the console renders for Pulumi runs. */
public final class TofuRunChanges {

  private TofuRunChanges() {}

  /**
   * What the plan applied by the run named for one resource. The state still decides what happened:
   * a planned action shows only when the state carries its effect.
   *
   * @param op a replace, import, forget or read; any other action is read from the state alone
   * @param movedFrom the URN the resource moved from, or null
   * @param replacing the attributes that forced a replacement
   */
  public record Planned(ChangeReport.Op op, String movedFrom, Set<String> replacing) {

    public Planned {
      replacing = replacing == null ? Set.of() : Set.copyOf(replacing);
    }
  }

  public static RunChanges between(
      Optional<TofuStateDocument> before,
      Optional<TofuStateDocument> after,
      String workspace,
      int maxSecretScanDepth) {
    return between(before, after, workspace, maxSecretScanDepth, Map.of());
  }

  /** As above, with the plan's named changes by URN; a missing plan reads the states alone. */
  public static RunChanges between(
      Optional<TofuStateDocument> before,
      Optional<TofuStateDocument> after,
      String workspace,
      int maxSecretScanDepth,
      Map<String, Planned> plan) {
    Map<String, JsonNode> old = resources(before, workspace);
    Map<String, JsonNode> current = resources(after, workspace);
    Map<String, JsonNode> oldRaw = raw(before, workspace);
    Map<String, JsonNode> currentRaw = raw(after, workspace);
    // The plan names a retyped resource under its new type, so fall back to the address.
    Map<String, Planned> byAddress = new HashMap<>();
    plan.forEach(
        (urn, planned) -> byAddress.putIfAbsent(RunChangeDeriver.resourceName(urn), planned));
    List<RunChanges.ResourceChange> changed = new ArrayList<>();
    List<RunChanges.ResourceChange> unchanged = new ArrayList<>();
    List<String> moved = new ArrayList<>();
    int sequence = 0;
    for (Map.Entry<String, JsonNode> entry : current.entrySet()) {
      String urn = entry.getKey();
      Planned planned = plan.getOrDefault(urn, byAddress.get(RunChangeDeriver.resourceName(urn)));
      String source =
          old.containsKey(urn) || planned == null ? null : oldUrn(planned.movedFrom(), old);
      boolean movedHere = source != null && !current.containsKey(source) && !moved.contains(source);
      if (movedHere) {
        moved.add(source);
      }
      String oldUrn = movedHere ? source : urn;
      JsonNode previous = old.get(oldUrn);
      JsonNode next = entry.getValue();
      boolean replaced =
          previous != null && planned != null && planned.op() == ChangeReport.Op.REPLACE;
      List<RunChanges.PropertyChange> properties =
          properties(
              previous == null ? null : previous.path("outputs"),
              next.path("outputs"),
              oldRaw.get(oldUrn),
              currentRaw.get(urn),
              replaced ? planned.replacing() : Set.of(),
              maxSecretScanDepth);
      ChangeReport.Op planOp = planned == null ? null : planned.op();
      ChangeReport.Op op =
          previous == null
              ? planOp == ChangeReport.Op.IMPORT ? ChangeReport.Op.IMPORT : ChangeReport.Op.CREATE
              : properties.isEmpty()
                  ? movedHere ? ChangeReport.Op.MOVE : ChangeReport.Op.SAME
                  : replaced ? ChangeReport.Op.REPLACE : ChangeReport.Op.UPDATE;
      Set<String> reasons =
          op == ChangeReport.Op.REPLACE
              ? replaceReasons(planned.replacing(), properties)
              : Set.of();
      RunChanges.ResourceChange change =
          change(sequence++, urn, next, op, properties, reasons, movedHere ? source : null);
      (op == ChangeReport.Op.SAME ? unchanged : changed).add(change);
    }
    for (Map.Entry<String, JsonNode> entry : old.entrySet()) {
      if (!current.containsKey(entry.getKey()) && !moved.contains(entry.getKey())) {
        JsonNode previous = entry.getValue();
        Planned planned =
            plan.getOrDefault(
                entry.getKey(), byAddress.get(RunChangeDeriver.resourceName(entry.getKey())));
        ChangeReport.Op op =
            planned != null && planned.op() == ChangeReport.Op.DISCARD
                ? ChangeReport.Op.DISCARD
                : ChangeReport.Op.DELETE;
        changed.add(
            change(
                sequence++,
                entry.getKey(),
                previous,
                op,
                properties(
                    previous.path("outputs"),
                    null,
                    oldRaw.get(entry.getKey()),
                    null,
                    Set.of(),
                    maxSecretScanDepth),
                Set.of(),
                null));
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

  // The plan's forcing attributes, minus any whose value the state masks.
  private static Set<String> replaceReasons(
      Set<String> replacing, List<RunChanges.PropertyChange> properties) {
    Set<String> reasons = new TreeSet<>();
    for (String path : replacing) {
      String top = path.split("[.\\[]", 2)[0];
      if (properties.stream().anyMatch(p -> p.path().equals(top) && !p.secret())) {
        reasons.add(path);
      }
    }
    return reasons;
  }

  // The plan names the old address under the new type, so match the old state by address.
  private static String oldUrn(String planned, Map<String, JsonNode> old) {
    if (planned == null || old.containsKey(planned)) {
      return planned;
    }
    String address = RunChangeDeriver.resourceName(planned);
    return old.keySet().stream()
        .filter(urn -> RunChangeDeriver.resourceName(urn).equals(address))
        .findFirst()
        .orElse(null);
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
      List<RunChanges.PropertyChange> properties,
      Set<String> replaceReasons,
      String movedFrom) {
    String type = resource.path("type").asText();
    return new RunChanges.ResourceChange(
        sequence,
        urn,
        type,
        RunChangeDeriver.resourceName(urn),
        op.wireValue(),
        properties,
        StatefulTypes.matches(type),
        List.copyOf(replaceReasons),
        movedFrom);
  }

  // Raw values decide what changed, so a rotated secret shows; only masked values are returned.
  private static List<RunChanges.PropertyChange> properties(
      JsonNode before,
      JsonNode after,
      JsonNode rawBefore,
      JsonNode rawAfter,
      Set<String> replacing,
      int maxDepth) {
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
      ChangeReport.DiffKind kind = diffKind(old, next);
      properties.add(
          new RunChanges.PropertyChange(
              key,
              (replacing.contains(key) ? forcingReplacement(kind) : kind).wireValue(),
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

  private static ChangeReport.DiffKind forcingReplacement(ChangeReport.DiffKind kind) {
    return switch (kind) {
      case ADD -> ChangeReport.DiffKind.ADD_REPLACE;
      case DELETE -> ChangeReport.DiffKind.DELETE_REPLACE;
      case UPDATE -> ChangeReport.DiffKind.UPDATE_REPLACE;
      default -> kind;
    };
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
