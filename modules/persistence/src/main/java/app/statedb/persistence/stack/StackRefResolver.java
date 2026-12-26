package app.statedb.persistence.stack;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.NonUniqueResultException;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves a {@code (org, project, stack)} path triple to a {@link StackRef}. A project of {@code
 * -} names a Terraform workspace by organization and name ({@link Workspace.Kind#pathProject}).
 * Lives here, not in any HTTP-shaped module, because both {@code pulumi-api} and {@code
 * console-api} need the same tenant-isolated JOIN; duplicating it would be a security risk if the
 * two copies drift.
 */
@ApplicationScoped
public class StackRefResolver {

  @Inject EntityManager em;

  @SuppressWarnings(
      "null") // JPA TypedQuery generics lack nullability annotations in static analysis
  public Optional<StackRef> resolve(String org, String project, String stack) {
    try {
      StackRef ref =
          em.createQuery(
                  """
                  SELECT new app.statedb.persistence.stack.StackRef(
                      s.id, s.workspaceId, s.orgId, o.name, p.name, s.name, s.version,
                      s.activeUpdateId, s.visibility, s.kind)
                  FROM Stack s
                  JOIN Project p ON p.id = s.projectId
                  JOIN Organization o ON o.id = s.orgId
                  WHERE o.name = :org
                    AND s.name = :stack
                    AND s.kind = :kind
                    AND (s.kind = app.statedb.persistence.stack.Workspace.Kind.tofu
                      OR p.name = :project)
                  """,
                  StackRef.class)
              .setParameter("org", org)
              .setParameter("project", project)
              .setParameter("stack", stack)
              .setParameter("kind", Workspace.Kind.forPathProject(project))
              .getSingleResult();
      return Optional.of(ref);
    } catch (NoResultException e) {
      return Optional.empty();
    } catch (NonUniqueResultException e) {
      // Unreachable under the stack-tree UNIQUE constraints
      // (organizations.name, projects(org_id,name), stacks(project_id,name)).
      // If it fires, the schema has been tampered with or duplicates were inserted via
      // a path that bypasses the constraints — refuse to guess which row is canonical.
      throw new IllegalStateException(
          "Stack-tree integrity violation: multiple rows match ("
              + org
              + "/"
              + project
              + "/"
              + stack
              + "). UNIQUE constraints on organizations.name, projects(org_id,name),"
              + " stacks(project_id,name) must have been bypassed.",
          e);
    }
  }

  /**
   * The same {@link StackRef}, resolved from the stack's primary key instead of its name triple.
   *
   * <p>For routes addressed by something that already carries a {@code stack_id} — an update id,
   * for instance — where re-deriving the name triple only to look it back up would be a round trip
   * that can also disagree with itself after a rename. Lives beside {@link #resolve} because it is
   * the same projection and must stay the same projection; two copies that drift would be a tenancy
   * bug, which is the reason this class exists at all.
   */
  @SuppressWarnings("null") // JPA TypedQuery generics lack nullability annotations
  public Optional<StackRef> resolveByStackId(UUID stackId) {
    if (stackId == null) {
      return Optional.empty();
    }
    try {
      StackRef ref =
          em.createQuery(
                  """
                  SELECT new app.statedb.persistence.stack.StackRef(
                      s.id, s.workspaceId, s.orgId, o.name, p.name, s.name, s.version,
                      s.activeUpdateId, s.visibility, s.kind)
                  FROM Stack s
                  JOIN Project p ON p.id = s.projectId
                  JOIN Organization o ON o.id = s.orgId
                  WHERE s.id = :stackId
                  """,
                  StackRef.class)
              .setParameter("stackId", stackId)
              .getSingleResult();
      return Optional.of(ref);
    } catch (NoResultException e) {
      return Optional.empty();
    }
  }
}
