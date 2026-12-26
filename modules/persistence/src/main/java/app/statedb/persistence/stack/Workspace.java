package app.statedb.persistence.stack;

import app.statedb.persistence.TimestampedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "workspaces")
public class Workspace extends TimestampedEntity {

  /** Project segment that addresses a Terraform workspace by organization and name alone. */
  public static final String TOFU_PATH_PROJECT = "-";

  public enum Kind {
    pulumi,
    tofu;

    /** A Terraform workspace's project is not part of its identity, so its paths use "-". */
    public String pathProject(String project) {
      return this == tofu ? TOFU_PATH_PROJECT : project;
    }

    /** The project a path segment names; a Terraform workspace's path names none. */
    public String projectInPath(String pathProject) {
      return this == tofu ? null : pathProject;
    }

    /** The kind a path's project segment addresses; "-" is reserved from Pulumi project names. */
    public static Kind forPathProject(String project) {
      return TOFU_PATH_PROJECT.equals(project) ? tofu : pulumi;
    }
  }

  @Column(name = "org_id", nullable = false)
  public UUID orgId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, columnDefinition = "text")
  public Kind kind;
}
