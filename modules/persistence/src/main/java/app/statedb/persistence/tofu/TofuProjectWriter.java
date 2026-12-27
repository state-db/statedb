package app.statedb.persistence.tofu;

import app.statedb.persistence.AdvisoryLock;
import app.statedb.persistence.NameGrammar;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.Workspace;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Terraform project writes; each organization's writes serialize on an advisory lock. */
@ApplicationScoped
public class TofuProjectWriter {

  static final String DEFAULT_PROJECT_NAME = "default";

  /** The default project's name when a Pulumi project already has {@code default}. */
  static final String DEFAULT_PROJECT_FALLBACK_NAME = "default-terraform";

  @Inject EntityManager em;
  @Inject AuditLog audit;

  /** The organization's Terraform projects, by name. */
  public static List<Project> list(UUID orgId) {
    return Project.list("orgId = ?1 and kind = ?2 order by name", orgId, Workspace.Kind.tofu);
  }

  /** A Terraform project of the organization by id. */
  public static Optional<Project> find(UUID orgId, UUID projectId) {
    return Project.<Project>findByIdOptional(projectId)
        .filter(p -> p.orgId.equals(orgId) && p.kind == Workspace.Kind.tofu);
  }

  /** A Terraform project of the organization by name. */
  public static Optional<Project> findByName(UUID orgId, String name) {
    return Project.find("orgId = ?1 and kind = ?2 and name = ?3", orgId, Workspace.Kind.tofu, name)
        .firstResultOptional();
  }

  /** The organization's default project, if it was created. */
  public static Optional<Project> findDefault(UUID orgId) {
    return Project.find("orgId = ?1 and kind = ?2 and isDefault = true", orgId, Workspace.Kind.tofu)
        .firstResultOptional();
  }

  /** The project that receives workspaces created without one, created on first use. */
  @Transactional
  public Project defaultProject(UUID orgId) {
    lock(orgId);
    Optional<Project> existing = findDefault(orgId);
    if (existing.isPresent()) {
      return existing.get();
    }
    releaseEmptyPulumiProject(orgId, DEFAULT_PROJECT_NAME);
    boolean taken = Project.count("orgId = ?1 and name = ?2", orgId, DEFAULT_PROJECT_NAME) > 0;
    return insert(orgId, taken ? DEFAULT_PROJECT_FALLBACK_NAME : DEFAULT_PROJECT_NAME, true);
  }

  /** Refused if a Terraform project, or a Pulumi project that holds a stack, has the name. */
  @Transactional
  public Project create(UUID orgId, String name) {
    NameGrammar.requireValid("project name", name);
    defaultProject(orgId);
    requireFree(orgId, name);
    Project project = insert(orgId, name, false);
    audit.record(AuditAction.PROJECT_CREATE, AuditTarget.project(orgId, project.id, name), null);
    return project;
  }

  /** Renames a project; its workspaces keep their names and ids. */
  @Transactional
  public Project rename(UUID orgId, UUID projectId, String name) {
    NameGrammar.requireValid("project name", name);
    lock(orgId);
    Project project = existing(orgId, projectId);
    if (name.equals(project.name)) {
      return project;
    }
    requireFree(orgId, name);
    audit.record(
        AuditAction.PROJECT_RENAME,
        AuditTarget.project(orgId, project.id, name),
        AuditDetail.of("from", project.name, "to", name));
    project.name = name;
    return project;
  }

  /** Refused if the project is the default or still holds a workspace. */
  @Transactional
  public void delete(UUID orgId, UUID projectId) {
    lock(orgId);
    Project managed = existing(orgId, projectId);
    if (managed.isDefault) {
      throw new TofuProjectException(
          TofuProjectException.Reason.DEFAULT_PROJECT, "the default project cannot be deleted");
    }
    if (Stack.count("projectId", managed.id) > 0) {
      throw new TofuProjectException(
          TofuProjectException.Reason.NOT_EMPTY,
          "move or delete the project's workspaces before deleting it");
    }
    managed.delete();
    audit.record(
        AuditAction.PROJECT_DELETE, AuditTarget.project(orgId, managed.id, managed.name), null);
  }

  /** Serializes the organization's Terraform project and workspace writes until the commit. */
  public void lock(UUID orgId) {
    em.createNativeQuery("SELECT pg_advisory_xact_lock(?1, hashtext(?2))")
        .setParameter(1, AdvisoryLock.TOFU_WORKSPACE_NAMESPACE)
        .setParameter(2, orgId.toString())
        .getSingleResult();
  }

  private void requireFree(UUID orgId, String name) {
    releaseEmptyPulumiProject(orgId, name);
    Optional<Project> holder =
        Project.find("orgId = ?1 and name = ?2", orgId, name).firstResultOptional();
    holder.ifPresent(
        project -> {
          throw new TofuProjectException(
              TofuProjectException.Reason.NAME_TAKEN,
              project.kind == Workspace.Kind.tofu
                  ? "project " + name + " already exists"
                  : "project name " + name + " is taken by a Pulumi project; choose another name");
        });
  }

  /** A Pulumi project outlives its last stack, and nothing lists it or can delete it by then. */
  private void releaseEmptyPulumiProject(UUID orgId, String name) {
    // FOR UPDATE waits for a stack being added, which the delete would otherwise cascade to.
    // Hibernate's pessimistic lock is FOR NO KEY UPDATE, which does not.
    List<?> ids =
        em.createNativeQuery(
                "SELECT id FROM projects WHERE org_id = ?1 AND name = ?2 AND kind = 'pulumi'"
                    + " FOR UPDATE",
                UUID.class)
            .setParameter(1, orgId)
            .setParameter(2, name)
            .getResultList();
    for (Object id : ids) {
      if (Stack.count("projectId", id) == 0) {
        Project.delete("id", id);
      }
    }
  }

  private static Project existing(UUID orgId, UUID projectId) {
    return find(orgId, projectId)
        .orElseThrow(
            () ->
                new TofuProjectException(
                    TofuProjectException.Reason.NOT_FOUND, "project not found"));
  }

  private static Project insert(UUID orgId, String name, boolean isDefault) {
    Project project = new Project();
    project.orgId = orgId;
    project.kind = Workspace.Kind.tofu;
    project.name = name;
    project.isDefault = isDefault;
    project.persistAndFlush();
    return project;
  }
}
