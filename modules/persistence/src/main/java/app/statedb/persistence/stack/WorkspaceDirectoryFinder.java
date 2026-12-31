package app.statedb.persistence.stack;

import app.statedb.persistence.DatabaseClock;
import app.statedb.persistence.drift.DriftStatusFinder;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.persistence.Tuple;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Aggregates visible stacks into directory leaves plus org/global totals: a Pulumi project, or a
 * Terraform root module, each placed under its VCS repository and folder root.
 *
 * <p>Uses native SQL to avoid hydrating every visible {@link Stack}, {@link
 * app.statedb.persistence.update.StackUpdate}, and {@link Snapshot} row on the console home page.
 * The visibility predicate mirrors {@link StackListFinder}'s Cedar-equivalent SQL read filter.
 */
@ApplicationScoped
public class WorkspaceDirectoryFinder {

  @Inject EntityManager em;

  @Inject DriftStatusFinder driftStatusFinder;

  public DirectoryResult find(UUID userId, String orgName) {
    String visibleStacks =
        """
        WITH visible_stacks AS (
          SELECT
            s.id AS stack_id,
            s.name AS stack_name,
            o.name AS org_name,
            p.id AS project_id,
            p.name AS project_name,
            p.kind AS project_kind,
            p.created_at AS project_created_at,
            COALESCE(sn.resource_count, tsv.resource_count, 0) AS resource_count,
            (tsv.present AND tsv.resource_count IS NULL) AS count_unknown,
            (l.stack_id IS NOT NULL OR lu.status = 'in-progress') AS is_running,
            (la.status = 'failed') AS is_failed,
        """
            + DriftStatusFinder.DRIFTED_SQL
            + """
            AS is_drifted,
            COALESCE(lu.started_at, s.updated_at) AS last_activity_at,
            vcs.repository_at,
            NULLIF(BTRIM(vcs.tags->>'vcs:kind'), '') AS vcs_kind,
            BTRIM(vcs.tags->>'vcs:owner') AS vcs_owner,
            BTRIM(vcs.tags->>'vcs:repo') AS vcs_repo,
            NULLIF(BTRIM(vcs.tags->>'vcs:root'), '') AS vcs_root
          FROM stacks s
          JOIN projects p ON p.id = s.project_id
          JOIN organizations o ON o.id = s.org_id
          LEFT JOIN stack_state ss ON ss.stack_id = s.id
          LEFT JOIN snapshots sn ON sn.id = ss.base_snapshot_id
          LEFT JOIN stack_locks l ON l.stack_id = s.id AND l.expires_at > now()
          LEFT JOIN LATERAL (
            SELECT v.resource_count, TRUE AS present
            FROM tofu_state_versions v
            WHERE v.stack_id = s.id
            ORDER BY v.version DESC
            LIMIT 1
          ) tsv ON TRUE
          LEFT JOIN LATERAL (
            SELECT u.status, u.started_at
            FROM stack_updates u
            WHERE u.stack_id = s.id
            ORDER BY u.started_at DESC, u.created_at DESC
            LIMIT 1
          ) lu ON TRUE
          LEFT JOIN LATERAL (
            SELECT u.status, u.version, u.tags, u.started_at, u.end_journal_seq
            FROM stack_updates u
            WHERE u.stack_id = s.id AND NOT u.dry_run
            ORDER BY u.version DESC
            LIMIT 1
          ) la ON TRUE
          -- Reuse the indexed version lookup when it also wins the journal ordering.
          LEFT JOIN LATERAL (
            SELECT la.tags, la.started_at
            WHERE p.kind = 'pulumi' AND la.end_journal_seq = ss.journal_seq
            UNION ALL
            (SELECT u.tags, u.started_at
             FROM stack_updates u
             WHERE p.kind = 'pulumi' AND la.version IS NOT NULL
               AND (la.end_journal_seq = ss.journal_seq) IS NOT TRUE
               AND u.stack_id = s.id AND NOT u.dry_run AND u.end_journal_seq IS NOT NULL
             ORDER BY u.end_journal_seq DESC, u.version DESC
             LIMIT 1)
          ) state_version ON TRUE
          -- Keep the host, folder and timestamp with the first complete repository pair.
          LEFT JOIN LATERAL (
            SELECT src.tags, src.repository_at
            FROM (VALUES (1, state_version.tags, state_version.started_at),
                         (2, s.tags, s.updated_at)) src(priority, tags, repository_at)
            WHERE BTRIM(src.tags->>'vcs:owner') <> '' AND BTRIM(src.tags->>'vcs:repo') <> ''
            ORDER BY src.priority
            LIMIT 1
          ) vcs ON TRUE
          WHERE p.kind = :kind
            AND (CAST(:orgName AS text) IS NULL OR o.name = :orgName)
            AND
        """
            + StackListFinder.READABLE_BY_USER_SQL
            + """
            )
            """;
    String pulumiProjects =
        visibleStacks
            + """
            , project_vcs AS (
              SELECT DISTINCT ON (project_id)
                project_id,
                vcs_kind,
                vcs_owner,
                vcs_repo,
                vcs_root
              FROM visible_stacks
              WHERE vcs_owner IS NOT NULL AND vcs_repo IS NOT NULL
              ORDER BY project_id, repository_at DESC, stack_id DESC
            )
            SELECT
              vs.org_name,
              vs.project_name,
              vs.project_kind,
              vs.project_created_at,
              pv.vcs_kind,
              pv.vcs_owner,
              pv.vcs_repo,
              pv.vcs_root,
              COUNT(*)::bigint AS stack_count,
              COALESCE(SUM(vs.resource_count), 0)::bigint AS resource_count,
              COUNT(*) FILTER (WHERE vs.is_running)::bigint AS running_count,
              COUNT(*) FILTER (WHERE vs.is_failed)::bigint AS failed_count,
              COUNT(*) FILTER (WHERE vs.is_drifted)::bigint AS drifted_count,
              MAX(vs.last_activity_at) AS last_activity_at
            FROM visible_stacks vs
            LEFT JOIN project_vcs pv ON pv.project_id = vs.project_id
            GROUP BY
              vs.org_name,
              vs.project_id,
              vs.project_name,
              vs.project_kind,
              vs.project_created_at,
              pv.vcs_kind,
              pv.vcs_owner,
              pv.vcs_repo,
              pv.vcs_root
            ORDER BY
              pv.vcs_owner NULLS LAST,
              pv.vcs_repo NULLS LAST,
              pv.vcs_root NULLS FIRST,
              vs.org_name,
              vs.project_name
            """;

    String terraformWorkspaces =
        visibleStacks
            + """
            SELECT
              org_name,
              project_name,
              project_created_at,
              stack_name,
              vcs_kind,
              vcs_owner,
              vcs_repo,
              vcs_root,
              resource_count::bigint AS resource_count,
              count_unknown,
              is_running,
              is_failed,
              is_drifted,
              last_activity_at
            FROM visible_stacks
            ORDER BY org_name, stack_name
            """;

    List<ProjectDirectoryEntry> entries = new ArrayList<>();
    for (Tuple row : rows(pulumiProjects, userId, orgName, Workspace.Kind.pulumi)) {
      entries.add(
          new ProjectDirectoryEntry(
              row.get("org_name", String.class),
              row.get("project_name", String.class),
              row.get("project_kind", String.class),
              DatabaseClock.toInstant(row.get("project_created_at")),
              row.get("vcs_kind", String.class),
              row.get("vcs_owner", String.class),
              row.get("vcs_repo", String.class),
              normalizeVcsRoot(row.get("vcs_root", String.class)),
              row.get("stack_count", Number.class).longValue(),
              row.get("resource_count", Number.class).longValue(),
              0,
              row.get("running_count", Number.class).longValue(),
              row.get("failed_count", Number.class).longValue(),
              row.get("drifted_count", Number.class).longValue(),
              DatabaseClock.toInstant(row.get("last_activity_at")),
              List.of(),
              List.of()));
    }
    entries.addAll(
        terraformLeaves(rows(terraformWorkspaces, userId, orgName, Workspace.Kind.tofu)));

    long totalStacks = 0;
    long totalResources = 0;
    long totalRunning = 0;
    long totalFailed = 0;
    long totalDrifted = 0;
    for (ProjectDirectoryEntry entry : entries) {
      totalDrifted += entry.driftedCount();
      totalStacks += entry.stackCount();
      totalResources += entry.resourceCount();
      totalRunning += entry.runningCount();
      totalFailed += entry.failedCount();
    }

    WorkspaceListFinder.WorkspaceOverview overview =
        new WorkspaceListFinder.WorkspaceOverview(
            totalStacks, entries.size(), totalResources, totalFailed, totalRunning, totalDrifted);
    return new DirectoryResult(entries, overview);
  }

  @SuppressWarnings("unchecked")
  private List<Tuple> rows(String sql, UUID userId, String orgName, Workspace.Kind kind) {
    Query query = em.createNativeQuery(sql, Tuple.class);
    query.setParameter("userId", userId);
    query.setParameter("orgName", orgName);
    query.setParameter("kind", kind.name());
    query.setParameter("driftSince", driftStatusFinder.since(Instant.now()));
    return query.getResultList();
  }

  /** Groups Terraform workspaces into leaves by repository and directory, else by HCP project. */
  static List<ProjectDirectoryEntry> terraformLeaves(List<Tuple> rows) {
    Map<List<String>, TerraformLeaf> leaves = new LinkedHashMap<>();
    for (Tuple row : rows) {
      TerraformWorkspaceRow workspace = TerraformWorkspaceRow.of(row);
      leaves.computeIfAbsent(workspace.leafKey(), k -> new TerraformLeaf(workspace)).add(workspace);
    }
    return leaves.values().stream().map(TerraformLeaf::entry).toList();
  }

  private record TerraformWorkspaceRow(
      String org,
      String project,
      Instant projectCreatedAt,
      String name,
      String vcsKind,
      String vcsOwner,
      String vcsRepo,
      String vcsRoot,
      long resourceCount,
      boolean countUnknown,
      boolean running,
      boolean failed,
      boolean drifted,
      Instant lastActivityAt) {

    static TerraformWorkspaceRow of(Tuple row) {
      return new TerraformWorkspaceRow(
          row.get("org_name", String.class),
          row.get("project_name", String.class),
          DatabaseClock.toInstant(row.get("project_created_at")),
          row.get("stack_name", String.class),
          row.get("vcs_kind", String.class),
          row.get("vcs_owner", String.class),
          row.get("vcs_repo", String.class),
          normalizeVcsRoot(row.get("vcs_root", String.class)),
          row.get("resource_count", Number.class).longValue(),
          Boolean.TRUE.equals(row.get("count_unknown")),
          Boolean.TRUE.equals(row.get("is_running")),
          Boolean.TRUE.equals(row.get("is_failed")),
          Boolean.TRUE.equals(row.get("is_drifted")),
          DatabaseClock.toInstant(row.get("last_activity_at")));
    }

    boolean linked() {
      return vcsOwner != null && vcsRepo != null;
    }

    List<String> leafKey() {
      return WorkspaceDirectoryFinder.leafKey(org, project, vcsKind, vcsOwner, vcsRepo, vcsRoot);
    }
  }

  private static final class TerraformLeaf {
    private final TerraformWorkspaceRow first;
    private final List<TerraformWorkspaceRow> workspaces = new ArrayList<>();

    TerraformLeaf(TerraformWorkspaceRow first) {
      this.first = first;
    }

    void add(TerraformWorkspaceRow workspace) {
      workspaces.add(workspace);
    }

    // A linked leaf is named for its directory, or the repository at its root.
    ProjectDirectoryEntry entry() {
      boolean linked = first.linked();
      String root = first.vcsRoot();
      String label =
          !linked
              ? first.project()
              : root == null ? first.vcsRepo() : root.substring(root.lastIndexOf('/') + 1);
      return new ProjectDirectoryEntry(
          first.org(),
          label,
          Workspace.Kind.tofu.name(),
          workspaces.stream()
              .map(TerraformWorkspaceRow::projectCreatedAt)
              .filter(Objects::nonNull)
              .min(Comparator.naturalOrder())
              .orElse(null),
          linked ? first.vcsKind() : null,
          linked ? first.vcsOwner() : null,
          linked ? first.vcsRepo() : null,
          linked ? root : null,
          workspaces.size(),
          workspaces.stream().mapToLong(TerraformWorkspaceRow::resourceCount).sum(),
          workspaces.stream().filter(TerraformWorkspaceRow::countUnknown).count(),
          workspaces.stream().filter(TerraformWorkspaceRow::running).count(),
          workspaces.stream().filter(TerraformWorkspaceRow::failed).count(),
          workspaces.stream().filter(TerraformWorkspaceRow::drifted).count(),
          workspaces.stream()
              .map(TerraformWorkspaceRow::lastActivityAt)
              .filter(Objects::nonNull)
              .max(Comparator.naturalOrder())
              .orElse(null),
          workspaces.stream().map(TerraformWorkspaceRow::project).distinct().sorted().toList(),
          workspaces.stream().map(TerraformWorkspaceRow::name).toList());
    }
  }

  // ASCII only, as the leaf query's COLLATE "C" LOWER folds it.
  private static String lower(String value) {
    if (value == null) {
      return null;
    }
    char[] chars = value.toCharArray();
    for (int i = 0; i < chars.length; i++) {
      if (chars[i] >= 'A' && chars[i] <= 'Z') {
        chars[i] = (char) (chars[i] + ('a' - 'A'));
      }
    }
    return new String(chars);
  }

  /** The visible workspaces of one Terraform leaf of {@link #find}, by name. */
  public List<StackSummary> terraformLeaf(
      UUID userId,
      String orgName,
      String vcsKind,
      String vcsOwner,
      String vcsRepo,
      String vcsRoot,
      String project) {
    boolean linked = vcsOwner != null && vcsRepo != null;
    if (!linked && project == null) {
      return List.of();
    }
    List<String> key = leafKey(orgName, project, vcsKind, vcsOwner, vcsRepo, vcsRoot);
    // SQL narrows by ASCII case whatever the collation; the leaf key then matches as find() does.
    Query query =
        em.createNativeQuery(
            """
            SELECT
              s.id AS stack_id,
              s.org_id,
              o.name AS org_name,
              p.name AS project_name,
              p.created_at AS project_created_at,
              s.name AS stack_name,
              s.version,
              NULLIF(BTRIM(s.tags->>'vcs:kind'), '') AS vcs_kind,
              NULLIF(BTRIM(s.tags->>'vcs:owner'), '') AS vcs_owner,
              NULLIF(BTRIM(s.tags->>'vcs:repo'), '') AS vcs_repo,
              NULLIF(BTRIM(s.tags->>'vcs:root'), '') AS vcs_root
            FROM stacks s
            JOIN projects p ON p.id = s.project_id
            JOIN organizations o ON o.id = s.org_id
            WHERE o.name = :orgName AND p.kind = 'tofu'
            """
                + (linked
                    ? """
                      AND LOWER(BTRIM(s.tags->>'vcs:repo') COLLATE "C")
                        = LOWER(CAST(:narrow AS text) COLLATE "C")
                      AND LOWER(BTRIM(s.tags->>'vcs:owner') COLLATE "C")
                        = LOWER(CAST(:owner AS text) COLLATE "C")
                      """
                    : """
                      AND p.name = :narrow
                      AND (NULLIF(BTRIM(s.tags->>'vcs:owner'), '') IS NULL
                           OR NULLIF(BTRIM(s.tags->>'vcs:repo'), '') IS NULL)
                      """)
                + "AND "
                + StackListFinder.READABLE_BY_USER_SQL
                + "ORDER BY s.name",
            Tuple.class);
    query.setParameter("orgName", orgName);
    query.setParameter("narrow", linked ? vcsRepo : project);
    if (linked) {
      query.setParameter("owner", vcsOwner);
    }
    query.setParameter("userId", userId);
    @SuppressWarnings("unchecked")
    List<Tuple> rows = query.getResultList();
    List<StackSummary> leaf = new ArrayList<>();
    for (Tuple row : rows) {
      String rowOwner = row.get("vcs_owner", String.class);
      String rowRepo = row.get("vcs_repo", String.class);
      String rowProject = row.get("project_name", String.class);
      List<String> rowKey =
          leafKey(
              orgName,
              rowProject,
              row.get("vcs_kind", String.class),
              rowOwner,
              rowRepo,
              row.get("vcs_root", String.class));
      if (!rowKey.equals(key) || (linked && project != null && !project.equals(rowProject))) {
        continue;
      }
      leaf.add(
          new StackSummary(
              row.get("stack_id", UUID.class),
              row.get("org_id", UUID.class),
              row.get("org_name", String.class),
              rowProject,
              DatabaseClock.toInstant(row.get("project_created_at")),
              row.get("stack_name", String.class),
              Workspace.Kind.tofu,
              row.get("version", Number.class).intValue(),
              null,
              null));
    }
    return leaf;
  }

  public boolean isOrganizationVisible(UUID userId, String orgName) {
    Query query =
        em.createNativeQuery(
            """
            SELECT 1
            FROM organizations o
            JOIN org_members m ON m.org_id = o.id
            WHERE o.name = :orgName AND m.user_id = :userId
            LIMIT 1
            """);
    query.setParameter("orgName", orgName);
    query.setParameter("userId", userId);
    return !query.getResultList().isEmpty();
  }

  // A repository leaf is its repository and root; an unlinked one is its project.
  private static List<String> leafKey(
      String org, String project, String kind, String owner, String repo, String root) {
    return owner != null && repo != null
        ? Arrays.asList(org, lower(kind), lower(owner), lower(repo), normalizeVcsRoot(root))
        : Arrays.asList(org, project);
  }

  public static String normalizeVcsRoot(String raw) {
    if (raw == null) {
      return null;
    }
    // Repeats to a fixed point, so a normalized root normalizes to itself.
    String normalized = raw.replace('\\', '/');
    String previous;
    do {
      previous = normalized;
      normalized = normalized.trim();
      if (normalized.startsWith("./")) {
        normalized = normalized.substring(2);
      } else if (normalized.startsWith("/")) {
        normalized = normalized.substring(1);
      } else if (normalized.endsWith("/")) {
        normalized = normalized.substring(0, normalized.length() - 1);
      }
    } while (!normalized.equals(previous));
    if (normalized.isEmpty() || ".".equals(normalized)) {
      return null;
    }
    return normalized;
  }

  public record ProjectDirectoryEntry(
      String org,
      String project,
      String kind,
      Instant projectCreatedAt,
      String vcsKind,
      String vcsOwner,
      String vcsRepo,
      String vcsRoot,
      long stackCount,
      long resourceCount,
      long unknownCount,
      long runningCount,
      long failedCount,
      long driftedCount,
      Instant lastActivityAt,
      List<String> hcpProjects,
      List<String> workspaceNames) {}

  public record DirectoryResult(
      List<ProjectDirectoryEntry> projects, WorkspaceListFinder.WorkspaceOverview overview) {}
}
