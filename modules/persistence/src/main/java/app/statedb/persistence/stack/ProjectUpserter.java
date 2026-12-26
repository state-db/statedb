package app.statedb.persistence.stack;

import app.statedb.persistence.PersistenceIds;
import app.statedb.persistence.RequestValidationException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.util.UUID;

/**
 * Concurrency-safe upsert of an implicit Pulumi project, shared by {@link StackCreator} and {@link
 * StackRenamer}: {@code ON CONFLICT DO NOTHING} then {@code SELECT}. Two concurrent callers that
 * target the same {@code (org, name)} project must not produce two project rows; the loser of the
 * insert race still reads back the winner's row.
 */
@ApplicationScoped
public class ProjectUpserter {

  @Inject EntityManager em;

  /**
   * Refuses a Terraform project's name, and {@code -}, which addresses Terraform workspaces in
   * console paths.
   */
  public UUID upsert(UUID orgId, String name) {
    if (Workspace.TOFU_PATH_PROJECT.equals(name)) {
      throw new RequestValidationException(
          "project name '-' is reserved; rename the project in Pulumi.yaml");
    }
    // Naming no key keeps this release working if a later one replaces the key.
    em.createNativeQuery(
            "INSERT INTO projects (id, org_id, kind, name) VALUES (?1, ?2, 'pulumi', ?3) "
                + "ON CONFLICT DO NOTHING")
        .setParameter(1, PersistenceIds.newId())
        .setParameter(2, orgId)
        .setParameter(3, name)
        .executeUpdate();
    Project project =
        Project.find("orgId = ?1 AND kind = ?2 AND name = ?3", orgId, Workspace.Kind.pulumi, name)
            .firstResult();
    if (project == null) {
      throw new RequestValidationException(
          "project name '" + name + "' is taken by a Terraform project; rename one of them");
    }
    return project.id;
  }
}
