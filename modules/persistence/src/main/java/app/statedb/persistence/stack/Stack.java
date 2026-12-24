package app.statedb.persistence.stack;

import app.statedb.persistence.TimestampedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "stacks", uniqueConstraints = @UniqueConstraint(columnNames = {"project_id", "name"}))
public class Stack extends TimestampedEntity {

  // Denormalized; the composite FKs require it to match
  // projects.org_id and workspaces.org_id for the referenced rows.
  @Column(name = "org_id", nullable = false)
  public UUID orgId;

  @Column(name = "project_id", nullable = false)
  public UUID projectId;

  @Column(nullable = false)
  public String name;

  @Column(name = "workspace_id", nullable = false, unique = true)
  public UUID workspaceId;

  // Repeats the workspace kind; composite FKs keep it equal to the project's and workspace's.
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, columnDefinition = "text")
  public Workspace.Kind kind = Workspace.Kind.pulumi;

  @Column(nullable = false)
  public int version = 0;

  @Column(name = "active_update_id")
  public UUID activeUpdateId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  public Map<String, String> tags;

  /** Org-wide member read — the default (GitHub's sense of "internal"). */
  public static final String VISIBILITY_INTERNAL = "internal";

  /** Readable only by owners, service accounts, and explicit policy_grants grantees. */
  public static final String VISIBILITY_PRIVATE = "private";

  // Plain String, not an enum: 'private' is a Java keyword, and the DB CHECK
  // already closes the value set.
  @Column(nullable = false)
  public String visibility = VISIBILITY_INTERNAL;

  // Read-only navigation: writers set projectId directly so the DB UNIQUE constraint
  // on (project_id, name) and the composite FK targets remain the source of truth.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "project_id", insertable = false, updatable = false)
  public Project project;

  // Read-only navigation: writers set workspaceId directly so the UNIQUE constraint on
  // workspace_id and the composite FK target remain the source of truth.
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "workspace_id", insertable = false, updatable = false)
  public Workspace workspace;

  /**
   * Clears {@code active_update_id} if it still names {@code updateId}, counting the update in
   * {@code version} when {@code bumpVersion}. Returns whether it was cleared.
   */
  public static boolean clearActiveUpdate(UUID stackId, UUID updateId, boolean bumpVersion) {
    String bump = bumpVersion ? "version = version + 1, " : "";
    // A targeted write, so a concurrent tag edit is not overwritten.
    return update(
            bump + "activeUpdateId = null where id = ?1 and activeUpdateId = ?2", stackId, updateId)
        > 0;
  }
}
