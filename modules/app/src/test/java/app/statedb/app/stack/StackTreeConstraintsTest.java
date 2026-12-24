package app.statedb.app.stack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.ProjectUpserter;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.stack.Workspace;
import io.quarkus.hibernate.orm.panache.Panache;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Schema-contract tests for the stack-tree tables. */
@QuarkusTest
class StackTreeConstraintsTest extends DatabaseTest {

  @Inject ProjectUpserter projectUpserter;

  @Test
  @TestTransaction
  void projectNameUniquePerOrg() {
    Organization orgA = newOrg("acme-proj-uniq-a");
    orgA.persistAndFlush();
    Organization orgB = newOrg("acme-proj-uniq-b");
    orgB.persistAndFlush();

    persistProject(orgA.id, "shared");
    persistProject(orgB.id, "shared");

    Project dup = new Project();
    dup.orgId = orgA.id;
    dup.name = "shared";
    assertThrows(Exception.class, dup::persistAndFlush);
  }

  @Test
  @TestTransaction
  void aPulumiStackCannotTakeATerraformProjectsName() {
    Organization org = newOrg("acme-proj-kind");
    org.persistAndFlush();
    persistProject(org.id, "networking", Workspace.Kind.tofu);

    assertThrows(
        RequestValidationException.class, () -> projectUpserter.upsert(org.id, "networking"));
  }

  @Test
  @TestTransaction
  void theStatementsOfTheReleaseBeforeKindsStillCreateAStack() {
    Organization org = newOrg("acme-no-kind");
    org.persistAndFlush();
    Workspace workspace = persistWorkspace(org.id);
    var em = Panache.getEntityManager();
    UUID projectId = UUID.randomUUID();
    em.createNativeQuery(
            "INSERT INTO projects (id, org_id, name) VALUES (?1, ?2, 'web') "
                + "ON CONFLICT (org_id, name) DO NOTHING")
        .setParameter(1, projectId)
        .setParameter(2, org.id)
        .executeUpdate();
    int stacks =
        em.createNativeQuery(
                "INSERT INTO stacks (id, org_id, project_id, workspace_id, name, version) "
                    + "VALUES (?1, ?2, ?3, ?4, 'dev', 0)")
            .setParameter(1, UUID.randomUUID())
            .setParameter(2, org.id)
            .setParameter(3, projectId)
            .setParameter(4, workspace.id)
            .executeUpdate();

    assertEquals(1, stacks);
    assertEquals(projectId, projectUpserter.upsert(org.id, "web"));
  }

  @Test
  @TestTransaction
  void aStackLivesOnlyInAProjectOfItsKind() {
    Organization org = newOrg("acme-kind-mismatch");
    org.persistAndFlush();
    Project terraform = persistProject(org.id, "net", Workspace.Kind.tofu);

    Stack pulumiStack = new Stack();
    pulumiStack.orgId = org.id;
    pulumiStack.projectId = terraform.id;
    pulumiStack.workspaceId = persistWorkspace(org.id).id;
    pulumiStack.name = "dev";
    assertThrows(Exception.class, pulumiStack::persistAndFlush);
  }

  @Test
  @TestTransaction
  void aWorkspaceKindMustMatchItsStack() {
    Organization org = newOrg("acme-workspace-kind");
    org.persistAndFlush();
    Project terraform = persistProject(org.id, "net", Workspace.Kind.tofu);

    Stack stack = new Stack();
    stack.orgId = org.id;
    stack.projectId = terraform.id;
    stack.workspaceId = persistWorkspace(org.id).id;
    stack.kind = Workspace.Kind.tofu;
    stack.name = "dev";
    assertThrows(Exception.class, stack::persistAndFlush);
  }

  @Test
  @TestTransaction
  void terraformWorkspaceNamesAreUniquePerOrg() {
    Organization org = newOrg("acme-tofu-names");
    org.persistAndFlush();
    Project net = persistProject(org.id, "net", Workspace.Kind.tofu);
    Project app = persistProject(org.id, "app", Workspace.Kind.tofu);
    persistTofuStack(org.id, net.id, "prod");

    assertThrows(Exception.class, () -> persistTofuStack(org.id, app.id, "prod"));
  }

  @Test
  @TestTransaction
  void dashIsNotAPulumiProjectName() {
    Organization org = newOrg("acme-dash");
    org.persistAndFlush();

    assertThrows(Exception.class, () -> persistProject(org.id, "-", Workspace.Kind.pulumi));
  }

  @Test
  @TestTransaction
  void anOrgHasOneDefaultTerraformProject() {
    Organization org = newOrg("acme-default");
    org.persistAndFlush();
    Project first = new Project();
    first.orgId = org.id;
    first.kind = Workspace.Kind.tofu;
    first.name = "default";
    first.isDefault = true;
    first.persistAndFlush();

    Project second = new Project();
    second.orgId = org.id;
    second.kind = Workspace.Kind.tofu;
    second.name = "other";
    second.isDefault = true;
    assertThrows(Exception.class, second::persistAndFlush);
  }

  @Test
  @TestTransaction
  void stackNameUniquePerProject() {
    Organization org = newOrg("acme-stack-uniq");
    org.persistAndFlush();
    Project projectA = persistProject(org.id, "proj-a");
    Project projectB = persistProject(org.id, "proj-b");

    persistStack(org.id, projectA.id, persistWorkspace(org.id).id, "dev");
    persistStack(org.id, projectB.id, persistWorkspace(org.id).id, "dev");

    Stack dup = new Stack();
    dup.orgId = org.id;
    dup.projectId = projectA.id;
    dup.workspaceId = persistWorkspace(org.id).id;
    dup.name = "dev";
    assertThrows(Exception.class, dup::persistAndFlush);
  }

  @Test
  @TestTransaction
  void stackWorkspaceIsOneToOne() {
    Organization org = newOrg("acme-workspace-uniq");
    org.persistAndFlush();
    Project project = persistProject(org.id, "proj");
    Workspace workspace = persistWorkspace(org.id);
    persistStack(org.id, project.id, workspace.id, "dev");

    Stack dup = new Stack();
    dup.orgId = org.id;
    dup.projectId = project.id;
    dup.workspaceId = workspace.id;
    dup.name = "prod";
    assertThrows(Exception.class, dup::persistAndFlush);
  }

  @Test
  @TestTransaction
  void stackProjectAndWorkspaceMustShareOrg() {
    Organization orgA = newOrg("acme-cross-org-a");
    orgA.persistAndFlush();
    Organization orgB = newOrg("acme-cross-org-b");
    orgB.persistAndFlush();
    Project project = persistProject(orgA.id, "proj");
    Workspace foreignWorkspace = persistWorkspace(orgB.id);

    // project belongs to orgA, workspace belongs to orgB — the composite FKs
    // must reject this regardless of which org_id we claim on the stack.
    Stack mismatch = new Stack();
    mismatch.orgId = orgA.id;
    mismatch.projectId = project.id;
    mismatch.workspaceId = foreignWorkspace.id;
    mismatch.name = "dev";
    assertThrows(Exception.class, mismatch::persistAndFlush);
  }

  @Test
  @TestTransaction
  void stackStateIsSingletonPerStack() {
    Stack stack = seedTree("acme-state-singleton", "proj", "dev");
    StackState first = new StackState();
    first.stackId = stack.id;
    first.persistAndFlush();

    StackState dup = new StackState();
    dup.stackId = stack.id;
    assertThrows(Exception.class, dup::persistAndFlush);
  }

  @Test
  @TestTransaction
  void workspaceKindIsConstrainedToKnownValues() {
    Organization org = newOrg("acme-kind-check");
    org.persistAndFlush();
    assertThrows(
        Exception.class,
        () ->
            Panache.getEntityManager()
                .createNativeQuery(
                    "INSERT INTO workspaces (id, org_id, kind) VALUES (?, ?, 'helm')")
                .setParameter(1, UUID.randomUUID())
                .setParameter(2, org.id)
                .executeUpdate());
  }

  @Test
  @TestTransaction
  void deletingWorkspaceCascadesToStackAndStackState() {
    Stack stack = seedTree("acme-cascade-ws", "proj", "dev");
    StackState state = new StackState();
    state.stackId = stack.id;
    state.persistAndFlush();
    UUID stackId = stack.id;
    UUID workspaceId = stack.workspaceId;

    Workspace.deleteById(workspaceId);
    Workspace.flush();

    // DB-side cascade runs underneath Hibernate's session cache, so findById would still see the
    // cached entity. count() issues fresh SQL.
    assertEquals(0, Stack.count("id", stackId), "stack must cascade with its workspace");
    assertEquals(0, StackState.count("stackId", stackId), "stack_state must cascade with stack");
  }

  @Test
  @TestTransaction
  void deletingOrgCascadesProjectsAndWorkspacesAndStacksAndState() {
    Stack stack = seedTree("acme-cascade-org", "proj", "dev");
    StackState state = new StackState();
    state.stackId = stack.id;
    state.persistAndFlush();
    Project project = Project.findById(stack.projectId);
    UUID orgId = project.orgId;

    Organization.deleteById(orgId);
    Organization.flush();

    assertEquals(0, Project.count("orgId", orgId), "projects must cascade with the org");
    assertEquals(0, Workspace.count("orgId", orgId), "workspaces must cascade with the org");
    assertEquals(0, Stack.count("id", stack.id), "stacks must cascade with the org");
    assertEquals(0, StackState.count("stackId", stack.id), "stack_state must cascade transitively");
  }

  private static Stack seedTree(String orgName, String projectName, String stackName) {
    Organization org = newOrg(orgName);
    org.persistAndFlush();
    Project project = persistProject(org.id, projectName);
    Workspace workspace = persistWorkspace(org.id);
    return persistStack(org.id, project.id, workspace.id, stackName);
  }

  private static Organization newOrg(String name) {
    Organization org = new Organization();
    org.name = name;
    org.displayName = name;
    return org;
  }

  private static Project persistProject(UUID orgId, String name) {
    return persistProject(orgId, name, Workspace.Kind.pulumi);
  }

  private static Project persistProject(UUID orgId, String name, Workspace.Kind kind) {
    Project p = new Project();
    p.orgId = orgId;
    p.name = name;
    p.kind = kind;
    p.persistAndFlush();
    return p;
  }

  private static Stack persistTofuStack(UUID orgId, UUID projectId, String name) {
    Workspace w = new Workspace();
    w.orgId = orgId;
    w.kind = Workspace.Kind.tofu;
    w.persistAndFlush();
    Stack s = new Stack();
    s.orgId = orgId;
    s.projectId = projectId;
    s.workspaceId = w.id;
    s.kind = Workspace.Kind.tofu;
    s.name = name;
    s.persistAndFlush();
    return s;
  }

  private static Workspace persistWorkspace(UUID orgId) {
    Workspace w = new Workspace();
    w.orgId = orgId;
    w.kind = Workspace.Kind.pulumi;
    w.persistAndFlush();
    return w;
  }

  private static Stack persistStack(UUID orgId, UUID projectId, UUID workspaceId, String name) {
    Stack s = new Stack();
    s.orgId = orgId;
    s.projectId = projectId;
    s.workspaceId = workspaceId;
    s.name = name;
    s.persistAndFlush();
    return s;
  }
}
