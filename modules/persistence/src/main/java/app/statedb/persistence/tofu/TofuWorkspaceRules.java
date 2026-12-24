package app.statedb.persistence.tofu;

import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.report.ChangeReport;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StateRollbackException;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** {@link WorkspaceRules} for a Terraform or OpenTofu workspace, whose state is its uploads. */
@ApplicationScoped
public class TofuWorkspaceRules implements WorkspaceRules {

  @Inject TofuStateWriter writer;
  @Inject CiRunLinks ciRuns;
  @Inject UpdateEventReader events;
  @Inject TofuPlanRecorder recorder;

  @Override
  public Workspace.Kind kind() {
    return Workspace.Kind.tofu;
  }

  @Override
  public boolean hasResources(StackRef ref) {
    // Unreadable (encrypted) state has no count and may still manage resources.
    return TofuStateVersion.currentHead(ref.stackId())
        .map(v -> v.resourceCount() == null || v.resourceCount() > 0)
        .orElse(false);
  }

  @Override
  public boolean lockedForDelete(StackRef ref, UUID activeUpdateId) {
    return activeUpdateId != null
        || StackLock.count("stackId = ?1 and expiresAt > current_timestamp", ref.stackId()) > 0;
  }

  @Override
  public CurrentState currentState(UUID stackId, String stackName) {
    Optional<TofuStateVersion> current = TofuStateVersion.current(stackId);
    Optional<TofuStateDocument> document = current.flatMap(TofuStateVersion::document);
    return new CurrentState(
        document
            .<JsonNode>map(d -> d.consoleResources(stackName))
            .orElse(JsonNodeFactory.instance.arrayNode()),
        current
            .map(version -> StackUpdate.<StackUpdate>findById(version.updateId))
            .map(update -> clientLabel(update.runtime))
            .orElse(null),
        document.isPresent());
  }

  @Override
  public Optional<StateExport> export(UUID stackId) {
    Optional<TofuStateVersion> current = TofuStateVersion.current(stackId);
    return current
        .flatMap(TofuStateVersion::document)
        .map(d -> new StateExport(current.get().version, current.get().serial, d.redacted()));
  }

  @Override
  public StateHistory stateHistory(UUID stackId, int page, int pageSize) {
    List<TofuStateVersion.Head> heads =
        TofuStateVersion.heads(stackId, (page - 1) * pageSize, pageSize);
    Map<UUID, Integer> restoredFrom = new HashMap<>();
    if (!heads.isEmpty()) {
      StackUpdate.<StackUpdate>list(
              "id in ?1", heads.stream().map(TofuStateVersion.Head::updateId).toList())
          .forEach(u -> restoredVersion(u).ifPresent(v -> restoredFrom.put(u.id, v)));
    }
    return new StateHistory(
        heads.stream()
            .map(
                h ->
                    new HistoryEntry(
                        h.version(),
                        h.serial(),
                        h.createdAt(),
                        h.updateId(),
                        h.resourceCount(),
                        restoredFrom.get(h.updateId()),
                        h.resourceCount() != null || h.redacted()))
            .toList(),
        TofuStateVersion.count("stackId", stackId));
  }

  @Override
  public Optional<StateExport> export(UUID stackId, int version) {
    return TofuStateVersion.atVersion(stackId, version)
        .flatMap(v -> v.document().map(d -> new StateExport(v.version, v.serial, d.redacted())));
  }

  @Override
  public RestorePreview restorePreview(StackRef ref, int version) {
    TofuStateVersion source = source(ref.stackId(), version);
    TofuStateVersion current = TofuStateVersion.current(ref.stackId()).orElseThrow();
    RunChanges changes =
        TofuRunChanges.between(
            current.document(),
            source.document(),
            ref.stackName(),
            ReportLimits.defaults().maxSecretScanDepth());
    TofuStateVersion.Head head = TofuStateVersion.currentHead(ref.stackId()).orElseThrow();
    String refusal = TofuStateWriter.restoreRefusal(source, head, current).orElse(null);
    return preview(changes, refusal, current.version, ref.stackId());
  }

  @Override
  public int restore(StackRef ref, UUID userId, int version, String expectedState) {
    UUID source = source(ref.stackId(), version).id;
    return writer.restoreTakingLock(ref.stackId(), userId, source, expectedState).version;
  }

  private static TofuStateVersion source(UUID stackId, int version) {
    return TofuStateVersion.atVersion(stackId, version)
        .orElseThrow(
            () ->
                new StateRollbackException(
                    StateRollbackException.Reason.NOT_FOUND, "no such state version"));
  }

  /** Counts the resources restoring would add, remove and change, by the run-change ops. */
  public static RestorePreview preview(
      RunChanges changes, String refusal, int currentVersion, UUID stackId) {
    int added = 0;
    int removed = 0;
    int changed = 0;
    for (RunChanges.ResourceChange change : changes.changed()) {
      if (ChangeReport.Op.CREATE.wireValue().equals(change.op())) {
        added++;
      } else if (ChangeReport.Op.DELETE.wireValue().equals(change.op())) {
        removed++;
      } else {
        changed++;
      }
    }
    return new RestorePreview(
        added,
        removed,
        changed,
        refusal,
        currentVersion,
        TofuStateWriter.stateToken(stackId, currentVersion));
  }

  private static Optional<Integer> restoredVersion(StackUpdate update) {
    return update.metadata != null
            && update.metadata.get(TofuStateWriter.RESTORED_FROM) instanceof Map<?, ?> from
            && from.get("version") instanceof Number number
        ? Optional.of(number.intValue())
        : Optional.empty();
  }

  // An applied run records no events; its changes are its state against the previous one.
  @Override
  public Optional<RunChanges> stateChanges(
      StackRef ref, StackUpdate update, int maxSecretScanDepth) {
    if (update.dryRun) {
      return Optional.empty();
    }
    Optional<TofuStateVersion> version =
        TofuStateVersion.<TofuStateVersion>find("updateId", update.id).firstResultOptional();
    Optional<TofuStateVersion> previous =
        version.flatMap(
            v ->
                TofuStateVersion.<TofuStateVersion>find(
                        "stackId = ?1 and version < ?2 order by version desc", v.stackId, v.version)
                    .firstResultOptional());
    return Optional.of(
        TofuRunChanges.between(
            previous.flatMap(TofuStateVersion::document),
            version.flatMap(TofuStateVersion::document),
            ref.stackName(),
            maxSecretScanDepth,
            plannedChanges(update)));
  }

  private static final int PLAN_EVENT_PAGE = 10_000;

  // The state alone cannot tell a move, import, forget, read or replace from its plain look-alike.
  private Map<String, TofuRunChanges.Planned> plannedChanges(StackUpdate apply) {
    Optional<UUID> plan = recorder.linkedPlan(apply);
    if (plan.isEmpty()) {
      return Map.of();
    }
    Map<String, TofuRunChanges.Planned> planned = new HashMap<>();
    // Paged so a large plan never hides an action; only the ones the state cannot tell are kept.
    int after = -1;
    List<StoredEvent> page;
    do {
      page = events.page(apply.stackId, plan.get(), after, PLAN_EVENT_PAGE).events();
      for (StoredEvent event : page) {
        JsonNode metadata = event.payload().path("resourcePreEvent").path("metadata");
        ChangeReport.Op op = ChangeReport.Op.fromWire(metadata.path("op").asText());
        String movedFrom = metadata.path("movedFrom").asText(null);
        if (movedFrom != null
            || op == ChangeReport.Op.REPLACE
            || op == ChangeReport.Op.IMPORT
            || op == ChangeReport.Op.DISCARD) {
          planned.put(
              metadata.path("urn").asText(),
              new TofuRunChanges.Planned(op, movedFrom, replacing(metadata.path("detailedDiff"))));
        }
        after = event.sequence();
      }
    } while (page.size() == PLAN_EVENT_PAGE);
    return planned;
  }

  // Top-level attributes only: the property rows list no nested path to mark.
  static Set<String> replacing(JsonNode detailedDiff) {
    Set<String> keys = new HashSet<>();
    detailedDiff
        .properties()
        .forEach(
            entry -> {
              if (ChangeReport.DiffKind.fromWire(entry.getValue().path("diffKind").asText())
                      .forcesReplacement()
                  && !entry.getKey().contains(".")
                  && !entry.getKey().contains("[")) {
                keys.add(entry.getKey());
              }
            });
    return keys;
  }

  /** "OpenTofu 1.9.0" or "Terraform 1.10.5", from the runtime the state upload recorded. */
  @Override
  public String clientLabel(String runtime) {
    if (runtime == null || runtime.isBlank()) {
      return null;
    }
    String[] parts = runtime.split(" ", 2);
    String name = "opentofu".equals(parts[0]) ? "OpenTofu" : "Terraform";
    return parts.length > 1 ? name + " " + parts[1] : name;
  }

  // Commit, pull request and plan links; the plan digest only compares plans and is not shown.
  @Override
  public Map<String, Object> runMetadata(StackUpdate update) {
    if (update.metadata == null) {
      return Map.of();
    }
    Map<String, Object> metadata = new LinkedHashMap<>(update.metadata);
    metadata.remove(TofuStateWriter.WRITE_LOCK);
    Map<String, Object> plan = new LinkedHashMap<>(TofuPlanRecorder.planDetails(update));
    plan.remove("digest");
    if (plan.isEmpty()) {
      metadata.remove("plan");
    } else {
      metadata.put("plan", plan);
    }
    return metadata;
  }

  // The Action sends the run link with its workflow and job; the CLIs send none.
  @Override
  public Optional<CiRunLinks.CiRun> ciRun(StackRef ref, StackUpdate update) {
    return ciRuns
        .read(ref.orgId(), TofuPlanRecorder.environmentOf(update))
        .map(run -> new CiRunLinks.CiRun(run.url(), null, run.workflow(), run.job()));
  }

  @Override
  public String reportTool(StackUpdate update) {
    return update.runtime != null && update.runtime.startsWith("opentofu")
        ? "OpenTofu"
        : "Terraform";
  }

  @Override
  public String reportRunKind(StackUpdate update) {
    if (update.dryRun) {
      return update.kind == StackUpdate.Kind.REFRESH ? ChangeReport.DRIFT_CHECK : "plan";
    }
    return update.kind.wireValue();
  }

  @Override
  public String consolePath(StackRef ref) {
    return String.join(
        "/", "", "console", ref.orgName(), ref.pathProject(), "workspaces", ref.stackName());
  }

  @Override
  public String runConsolePath(StackRef ref, StackUpdate update) {
    return consolePath(ref) + (update.dryRun ? "/plans/" + update.id : "/runs/" + update.version);
  }
}
