package app.statedb.persistence.report;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.report.ChangeReport.Bucket;
import app.statedb.persistence.report.ChangeReport.Coordinates;
import app.statedb.persistence.report.ChangeReport.DestructiveChange;
import app.statedb.persistence.report.ChangeReport.DiagnosticSeverity;
import app.statedb.persistence.report.ChangeReport.DiffKind;
import app.statedb.persistence.report.ChangeReport.Op;
import app.statedb.persistence.report.ChangeReport.PropertyChange;
import app.statedb.persistence.report.ChangeReport.ResourceChange;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Projects the canonical {@link RunChanges} model into the smaller, value-free report model.
 *
 * <p>Event-to-diff semantics belong to {@link RunChangeDeriver}. This class owns only report
 * sanitization, report budgets, summary counts, and diagnostic counts.
 */
@ApplicationScoped
public class ChangeReportDeriver {

  private final RunChangeDeriver changeDeriver;

  @Inject
  public ChangeReportDeriver(RunChangeDeriver changeDeriver) {
    this.changeDeriver = changeDeriver;
  }

  /** {@code rules} name the tool and run kind for the stack's workspace. */
  public ChangeReport derive(
      StackRef ref,
      StackUpdate update,
      List<StoredEvent> events,
      ReportLimits limits,
      WorkspaceRules rules) {
    Map<Op, Integer> counts = new EnumMap<>(Op.class);
    Map<DiagnosticSeverity, Integer> diagnostics = new EnumMap<>(DiagnosticSeverity.class);
    String result = null;
    boolean summarized = false;
    for (StoredEvent event : events == null ? List.<StoredEvent>of() : events) {
      JsonNode payload = event.payload();
      if (payload == null) {
        continue;
      }
      if ("summary".equals(event.kind())) {
        JsonNode summary = payload.path("summaryEvent");
        summarized = true;
        result = textOrNull(summary.path("result"));
        readCounts(summary.path("resourceChanges"), counts);
      } else if ("diagnostic".equals(event.kind())) {
        String severity = textOrNull(payload.path("diagnosticEvent").path("severity"));
        if (severity != null) {
          diagnostics.merge(DiagnosticSeverity.fromWire(severity), 1, Integer::sum);
        }
      }
    }

    RunChanges changes =
        changeDeriver.derive(
            events, limits.maxSecretScanDepth(), update.kind == StackUpdate.Kind.REFRESH);
    List<ResourceChange> resources = new ArrayList<>();
    boolean truncated = false;
    for (RunChanges.ResourceChange raw : changes.changed()) {
      if (resources.size() == limits.maxResources()) {
        truncated = true;
        break;
      }
      Built built = build(raw, limits);
      truncated |= built.truncated();
      resources.add(built.change());
    }

    Destructive destructive = destructive(changes.changed(), limits);
    truncated |= destructive.truncated();
    DriftFound drift = drift(changes.changed(), limits);
    truncated |= drift.truncated();

    ReportText.Text org = ReportText.neutralize(ref.orgName(), limits.maxFieldCodePoints());
    ReportText.Text project = ReportText.neutralize(ref.projectName(), limits.maxFieldCodePoints());
    ReportText.Text stack = ReportText.neutralize(ref.stackName(), limits.maxFieldCodePoints());
    truncated |= org.truncated() || project.truncated() || stack.truncated();
    ReportText.Text engineResult = ReportText.neutralize(result, limits.maxFieldCodePoints());

    Map<ChangeReport.Bucket, Integer> totals =
        summarized ? ChangeReport.Bucket.fold(counts) : countRows(changes.changed());
    return new ChangeReport(
        update.stackId,
        update.id,
        update.dryRun ? null : Integer.valueOf(update.version),
        new Coordinates(org.value(), project.value(), stack.value()),
        rules.reportTool(update),
        rules.reportRunKind(update),
        update.status.wireValue(),
        update.dryRun,
        engineResult.isEmpty() ? null : engineResult.value(),
        counts,
        totals,
        summarized ? ChangeReport.CountSource.ENGINE : ChangeReport.CountSource.ROWS,
        resources,
        destructive.summary(),
        drift.summary(),
        diagnostics,
        update.startedAt,
        update.endedAt,
        truncated);
  }

  // The rows are capped, and a report that cut them must still count every change.
  private static Map<ChangeReport.Bucket, Integer> countRows(List<RunChanges.ResourceChange> all) {
    Map<ChangeReport.Bucket, Integer> totals = new EnumMap<>(ChangeReport.Bucket.class);
    for (RunChanges.ResourceChange raw : all) {
      ChangeReport.Bucket bucket = Bucket.of(Op.fromWire(raw.op()));
      if (bucket != null) {
        totals.merge(bucket, 1, Integer::sum);
      }
    }
    return totals;
  }

  private static Built build(RunChanges.ResourceChange raw, ReportLimits limits) {
    ReportText.Text urn = ReportText.neutralize(raw.urn(), limits.maxFieldCodePoints());
    ReportText.Text type = ReportText.neutralize(raw.type(), limits.maxFieldCodePoints());
    ReportText.Text name = ReportText.neutralize(raw.name(), limits.maxFieldCodePoints());
    boolean truncated = urn.truncated() || type.truncated() || name.truncated();
    ReportText.Text movedFrom =
        raw.movedFrom() == null
            ? null
            : ReportText.neutralize(
                RunChangeDeriver.resourceName(raw.movedFrom()), limits.maxFieldCodePoints());
    truncated |= movedFrom != null && movedFrom.truncated();
    List<PropertyChange> properties = new ArrayList<>();
    boolean propertiesTruncated = false;
    for (RunChanges.PropertyChange rawProperty : raw.properties()) {
      if (rawProperty.internal()) {
        continue;
      }
      if (properties.size() == limits.maxPropertiesPerResource()) {
        propertiesTruncated = true;
        break;
      }
      ReportText.Text path = ReportText.neutralize(rawProperty.path(), limits.maxFieldCodePoints());
      truncated |= path.truncated();
      properties.add(
          new PropertyChange(
              path.value(), DiffKind.fromWire(rawProperty.kind()), rawProperty.secret()));
    }
    return new Built(
        new ResourceChange(
            urn.value(),
            type.value(),
            name.value(),
            Op.fromWire(raw.op()),
            properties,
            propertiesTruncated,
            movedFrom == null ? null : movedFrom.value()),
        truncated || propertiesTruncated);
  }

  /** Counts every changed resource as drift, and names the first few stateful ones. */
  private static DriftFound drift(List<RunChanges.ResourceChange> changed, ReportLimits limits) {
    int stateful = 0;
    List<DestructiveChange> named = new ArrayList<>();
    boolean truncated = false;
    for (RunChanges.ResourceChange raw : changed) {
      if (!raw.stateful()) {
        continue;
      }
      stateful++;
      if (named.size() == ReportLimits.MAX_CALLOUT_RESOURCES) {
        continue;
      }
      ReportText.Text urn = ReportText.neutralize(raw.urn(), limits.maxFieldCodePoints());
      ReportText.Text type = ReportText.neutralize(raw.type(), limits.maxFieldCodePoints());
      ReportText.Text name = ReportText.neutralize(raw.name(), limits.maxFieldCodePoints());
      truncated |= urn.truncated() || type.truncated() || name.truncated();
      named.add(
          new DestructiveChange(
              urn.value(), type.value(), name.value(), Op.fromWire(raw.op()), true, List.of(), 0));
    }
    return new DriftFound(new ChangeReport.Drift(changed.size(), stateful, named), truncated);
  }

  private record DriftFound(ChangeReport.Drift summary, boolean truncated) {}

  // A forget leaves the object in place, so only a delete or replace of stateful data can lose it.
  private static boolean dataLoss(RunChanges.ResourceChange raw) {
    Bucket bucket = Bucket.of(Op.fromWire(raw.op()));
    return raw.stateful() && (bucket == Bucket.DELETE || bucket == Bucket.REPLACE);
  }

  /** Counts every destructive change, and names the first few: stateful, then by review order. */
  private static Destructive destructive(
      List<RunChanges.ResourceChange> changed, ReportLimits limits) {
    int replaces = 0;
    int deletes = 0;
    int discards = 0;
    int stateful = 0;
    List<RunChanges.ResourceChange> named = new ArrayList<>();
    for (RunChanges.ResourceChange raw : changed) {
      Op op = Op.fromWire(raw.op());
      if (!op.isDestructive()) {
        continue;
      }
      switch (Bucket.of(op)) {
        case DELETE -> deletes++;
        case REPLACE -> replaces++;
        default -> discards++;
      }
      if (dataLoss(raw)) {
        stateful++;
      }
      named.add(raw);
    }
    named.sort(
        Comparator.<RunChanges.ResourceChange, Boolean>comparing(raw -> !dataLoss(raw))
            .thenComparingInt(raw -> Bucket.of(Op.fromWire(raw.op())).reviewPriority()));
    List<DestructiveChange> resources = new ArrayList<>();
    boolean truncated = false;
    for (RunChanges.ResourceChange raw : named) {
      if (resources.size() == ReportLimits.MAX_CALLOUT_RESOURCES) {
        break;
      }
      ReportText.Text urn = ReportText.neutralize(raw.urn(), limits.maxFieldCodePoints());
      ReportText.Text type = ReportText.neutralize(raw.type(), limits.maxFieldCodePoints());
      ReportText.Text name = ReportText.neutralize(raw.name(), limits.maxFieldCodePoints());
      truncated |= urn.truncated() || type.truncated() || name.truncated();
      // Counted after sanitizing, so "and N more" never counts a reason that renders as nothing.
      List<String> visible = new ArrayList<>();
      for (String reason : raw.replaceReasons()) {
        ReportText.Text path = ReportText.neutralize(reason, limits.maxFieldCodePoints());
        if (!path.isEmpty()) {
          truncated |= path.truncated();
          visible.add(path.value());
        }
      }
      List<String> reasons =
          visible.subList(0, Math.min(visible.size(), ReportLimits.MAX_REPLACE_REASONS));
      resources.add(
          new DestructiveChange(
              urn.value(),
              type.value(),
              name.value(),
              Op.fromWire(raw.op()),
              raw.stateful(),
              reasons,
              visible.size() - reasons.size()));
    }
    return new Destructive(
        new ChangeReport.Destructive(replaces, deletes, discards, stateful, resources), truncated);
  }

  private static void readCounts(JsonNode resourceChanges, Map<Op, Integer> counts) {
    if (!resourceChanges.isObject()) {
      return;
    }
    Iterator<Map.Entry<String, JsonNode>> fields = resourceChanges.fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> entry = fields.next();
      if (entry.getValue().isNumber()) {
        counts.merge(Op.fromWire(entry.getKey()), entry.getValue().asInt(), Integer::sum);
      }
    }
  }

  private static String textOrNull(JsonNode node) {
    return node != null && node.isTextual() ? node.asText() : null;
  }

  private record Built(ResourceChange change, boolean truncated) {}

  private record Destructive(ChangeReport.Destructive summary, boolean truncated) {}
}
