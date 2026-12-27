package app.statedb.persistence.stack;

import app.statedb.persistence.events.UpdateEvent;
import app.statedb.persistence.report.ChangeReport;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.report.SecretSentinel;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.panache.common.Page;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** {@link WorkspaceRules} for a Pulumi stack, whose state is its journal and snapshots. */
@ApplicationScoped
public class PulumiWorkspaceRules implements WorkspaceRules {

  private static final String ROOT_STACK_TYPE = "pulumi:pulumi:Stack";

  @Inject StackAssembler assembler;
  @Inject StackImporter importer;
  @Inject CiRunLinks ciRuns;

  @Override
  public Workspace.Kind kind() {
    return Workspace.Kind.pulumi;
  }

  @Override
  public boolean hasResources(StackRef ref) {
    JsonNode resources = assembler.assemble(ref.stackId()).deployment().required("resources");
    for (JsonNode resource : resources) {
      if (!ROOT_STACK_TYPE.equals(resource.path("type").asText())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public boolean lockedForDelete(StackRef ref, UUID activeUpdateId) {
    return activeUpdateId != null;
  }

  @Override
  public CurrentState currentState(UUID stackId, String stackName) {
    JsonNode deployment = assembler.assemble(stackId).deployment();
    return new CurrentState(
        deployment.path("resources"),
        deployment.path("manifest").path("version").textValue(),
        true);
  }

  @Override
  public Optional<StateExport> export(UUID stackId) {
    AssembledDeployment assembled = assembler.assemble(stackId);
    return Optional.of(new StateExport(assembled.version(), null, assembled.deployment()));
  }

  @Override
  public StateHistory stateHistory(UUID stackId, int page, int pageSize) {
    PanacheQuery<StackUpdate> query =
        StackUpdate.find(
            "stackId = ?1 and dryRun = false and endJournalSeq is not null"
                + " order by endJournalSeq desc, version desc",
            stackId);
    long total = query.count();
    List<StackUpdate> updates = query.page(Page.of(page - 1, pageSize)).list();
    Map<UUID, JsonNode> changes = new HashMap<>();
    Map<Integer, Integer> snapshotCounts = new HashMap<>();
    if (!updates.isEmpty()) {
      UpdateEvent.<UpdateEvent>list(
              "kind = ?1 and updateId in ?2", "summary", updates.stream().map(u -> u.id).toList())
          .forEach(
              e -> changes.put(e.updateId, e.payload.path("summaryEvent").path("resourceChanges")));
      List<Integer> snapshotVersions =
          updates.stream().map(u -> u.baseSnapshotVersion).filter(Objects::nonNull).toList();
      if (!snapshotVersions.isEmpty()) {
        // A projection keeps checkpoints, which can be megabytes, out of the listing.
        Snapshot.getEntityManager()
            .createQuery(
                "select s.version, s.resourceCount from Snapshot s"
                    + " where s.stackId = :stackId and s.version in :versions",
                Object[].class)
            .setParameter("stackId", stackId)
            .setParameter("versions", snapshotVersions)
            .getResultList()
            .forEach(r -> snapshotCounts.put((Integer) r[0], (Integer) r[1]));
      }
    }
    return new StateHistory(
        updates.stream()
            .map(
                u ->
                    new HistoryEntry(
                        u.version,
                        null,
                        u.endedAt == null ? u.startedAt : u.endedAt,
                        u.id,
                        u.baseSnapshotVersion != null
                            ? snapshotCounts.get(u.baseSnapshotVersion)
                            : resourcesAfter(changes.get(u.id)),
                        restoredVersion(u),
                        true))
            .toList(),
        total);
  }

  // A summary counts each step by op; every op but a delete leaves its resource in the state.
  private static Integer resourcesAfter(JsonNode resourceChanges) {
    if (resourceChanges == null || !resourceChanges.isObject()) {
      return null;
    }
    int count = 0;
    for (Map.Entry<String, JsonNode> op : resourceChanges.properties()) {
      if (!REMOVING_OPS.contains(op.getKey())) {
        count += op.getValue().asInt();
      }
    }
    return count;
  }

  private static final Set<String> REMOVING_OPS =
      Set.of("delete", "delete-replaced", "discard", "remove-pending-replace");

  // A client sets an update's metadata, so only the server's own import names a restore.
  private static Integer restoredVersion(StackUpdate update) {
    return update.kind == StackUpdate.Kind.IMPORT
            && update.metadata != null
            && update.metadata.get(StackImporter.RESTORED_FROM) instanceof Map<?, ?> from
            && from.get("version") instanceof Number number
        ? number.intValue()
        : null;
  }

  @Override
  @Transactional
  public Optional<StateExport> export(UUID stackId, int version) {
    StackRowLocks.shareState(stackId);
    return StackUpdate.<StackUpdate>find(
            "stackId = ?1 and version = ?2 and dryRun = false", stackId, version)
        .firstResultOptional()
        .filter(u -> u.endJournalSeq != null)
        .map(u -> assembler.assembleAt(stackId, u.endJournalSeq, u.version))
        .map(a -> new StateExport(a.version(), null, masked(a.deployment())));
  }

  // Ciphertext and the secrets provider's key material stay on the server.
  private static JsonNode masked(JsonNode deployment) {
    int depth = ReportLimits.defaults().maxSecretScanDepth();
    ObjectNode masked = (ObjectNode) SecretSentinel.redact(deployment, depth);
    if (masked.has("secrets_providers")) {
      masked.put("secrets_providers", "[secret]");
    }
    return masked;
  }

  @Override
  @Transactional
  public RestorePreview restorePreview(StackRef ref, int version) {
    StackRowLocks.shareState(ref.stackId());
    StackUpdate source = StackImporter.restorable(ref.stackId(), version);
    int currentVersion = StackImporter.currentVersion(ref.stackId());
    AssembledDeployment current = assembler.assemble(ref.stackId());
    AssembledDeployment restored =
        assembler.assembleAt(ref.stackId(), source.endJournalSeq, version);
    return diff(
        current.deployment().path("resources"),
        restored.deployment().path("resources"),
        StackImporter.restoreRefusal(ref.stackId(), version, currentVersion, current, restored)
            .orElse(null),
        currentVersion,
        StackImporter.stateToken(ref.stackId(), currentVersion, current));
  }

  /** Compares resources by URN, ignoring the timestamps every step rewrites. */
  static RestorePreview diff(
      JsonNode current,
      JsonNode restored,
      String refusal,
      int currentVersion,
      String currentState) {
    Map<String, JsonNode> before = byKey(current);
    Map<String, JsonNode> after = byKey(restored);
    int added = 0;
    int changed = 0;
    for (Map.Entry<String, JsonNode> entry : after.entrySet()) {
      JsonNode previous = before.get(entry.getKey());
      if (previous == null) {
        added++;
      } else if (!previous.equals(entry.getValue())) {
        changed++;
      }
    }
    int removed = (int) before.keySet().stream().filter(key -> !after.containsKey(key)).count();
    return new RestorePreview(added, removed, changed, refusal, currentVersion, currentState);
  }

  // A replacement leaves copies pending deletion under the live resource's URN, so they key apart.
  private static Map<String, JsonNode> byKey(JsonNode resources) {
    Map<String, JsonNode> byKey = new LinkedHashMap<>();
    Map<String, Integer> seen = new HashMap<>();
    for (JsonNode resource : resources) {
      ObjectNode copy = resource.deepCopy();
      copy.remove(List.of("created", "modified"));
      String urn = resource.path("urn").asText();
      String key = resource.path("delete").asBoolean() ? urn + " delete" : urn;
      byKey.put(key + " " + seen.merge(key, 1, Integer::sum), copy);
    }
    return byKey;
  }

  @Override
  public int restore(StackRef ref, UUID userId, int version, String expectedState) {
    return importer.restoreVersion(ref.stackId(), userId, version, expectedState).version;
  }

  @Override
  public Optional<RunChanges> stateChanges(
      StackRef ref, StackUpdate update, int maxSecretScanDepth) {
    return Optional.empty();
  }

  @Override
  public String clientLabel(String runtime) {
    return runtime;
  }

  @Override
  public Map<String, Object> runMetadata(StackUpdate update) {
    return update.metadata == null ? Map.of() : update.metadata;
  }

  // The CLI fills ci.build.url and ci.system from its own CI detection.
  @Override
  @SuppressWarnings("unchecked")
  public Optional<CiRunLinks.CiRun> ciRun(StackRef ref, StackUpdate update) {
    return update.metadata != null && update.metadata.get("environment") instanceof Map<?, ?> env
        ? ciRuns.read(ref.orgId(), (Map<String, Object>) env)
        : Optional.empty();
  }

  @Override
  public String reportTool(StackUpdate update) {
    return "Pulumi";
  }

  @Override
  public String reportRunKind(StackUpdate update) {
    return update.dryRun && update.kind == StackUpdate.Kind.REFRESH
        ? ChangeReport.DRIFT_CHECK
        : update.kind.wireValue();
  }

  @Override
  public String consolePath(StackRef ref) {
    return String.join("/", "", "console", ref.orgName(), ref.projectName(), ref.stackName());
  }

  @Override
  public String runConsolePath(StackRef ref, StackUpdate update) {
    return consolePath(ref)
        + (update.dryRun ? "/previews/" + update.id : "/updates/" + update.version);
  }
}
