package app.statedb.app.audit;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.app.TestDb;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuWorkspaceRepository;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Lock breaks, cancels, state writes outside a run, and stack and project lifecycle changes. */
@QuarkusTest
class StateChangeAuditTest extends DatabaseTest {

  private static final String ORG = "audit-changes";
  private static final String TOKEN = "audit-changes-token";
  private static final String MEMBER_TOKEN = "audit-changes-member";
  private static final String TFE = "/tfe/api/v2/";
  private static final String STACKS = "/pulumi/api/stacks/" + ORG + "/app/";

  @Inject TofuWorkspaceRepository repositories;

  @Test
  void pulumiImportCancelRenameAndDeleteAreRecorded() {
    TestDb.SeededStackOwner owner = db.seedOwnerWithStack(ORG, TOKEN, "app", "dev");
    UUID stackId = owner.stack().stackId();

    pulumi()
        .contentType("application/json")
        .body(Map.of("version", 3, "deployment", Map.of("resources", List.of())))
        .post(STACKS + "dev/import")
        .then()
        .statusCode(200);
    AuditEvent imported = AuditEvents.only(AuditAction.STATE_IMPORT);
    assertEquals(stackId, imported.targetId);
    assertEquals(owner.userId(), imported.actorUserId);

    TestDb.ActiveUpdate update = db.seedActiveUpdate(stackId, StackUpdate.Kind.UPDATE);
    pulumi().post(STACKS + "dev/update/" + update.updateId() + "/cancel").then().statusCode(204);
    AuditEvent cancel = AuditEvents.only(AuditAction.UPDATE_CANCEL);
    assertEquals(update.updateId().toString(), cancel.detail.path("updateId").asText());
    assertEquals("in-progress", cancel.detail.path("status").asText());

    pulumi()
        .contentType("application/json")
        .body(Map.of("newName", "staging", "newProject", ""))
        .post(STACKS + "dev/rename")
        .then()
        .statusCode(200);
    AuditEvent rename = AuditEvents.only(AuditAction.STACK_RENAME);
    assertEquals("app/dev", rename.detail.path("from").asText());
    assertEquals("app/staging", rename.detail.path("to").asText());
    assertEquals("app/staging", rename.targetName);

    pulumi().delete(STACKS + "staging").then().statusCode(200);
    AuditEvent delete = AuditEvents.only(AuditAction.STACK_DELETE);
    assertEquals(stackId, delete.targetId);
    assertFalse(delete.detail.path("force").asBoolean());
  }

  @Test
  void terraformLockBreaksAndForcedWritesAreRecorded() {
    db.seedOwner(ORG, TOKEN);
    UUID memberId = db.seedMember(ORG, "audit-member", OrgMember.Role.member, MEMBER_TOKEN);
    String id = createWorkspace("net");

    lock(TOKEN, id);
    // Breaking another user's lock needs stack:Unlock; the refusal is recorded.
    as(MEMBER_TOKEN)
        .post(TFE + "workspaces/" + id + "/actions/force-unlock")
        .then()
        .statusCode(403);
    AuditEvent denied = AuditEvents.only(AuditAction.LOCK_FORCE_UNLOCK);
    assertEquals(AuditEvent.Outcome.denied, denied.outcome);
    assertEquals(memberId, denied.actorUserId);
    assertFalse(denied.detail.path("own").asBoolean());

    as(TOKEN).post(TFE + "workspaces/" + id + "/actions/force-unlock").then().statusCode(200);
    List<AuditEvent> unlocks = AuditEvents.of(AuditAction.LOCK_FORCE_UNLOCK);
    assertEquals(2, unlocks.size());
    assertEquals(AuditEvent.Outcome.succeeded, unlocks.get(1).outcome);
    assertTrue(unlocks.get(1).detail.path("own").asBoolean());

    lock(TOKEN, id);
    write(id, 2, TerraformStates.LINEAGE, false).then().statusCode(201);
    write(id, 3, TerraformStates.LINEAGE, true).then().statusCode(201);
    assertTrue(AuditEvents.of(AuditAction.STATE_FORCE_WRITE).isEmpty());

    write(id, 1, TerraformStates.LINEAGE, true).then().statusCode(201);
    AuditEvent backwards = AuditEvents.only(AuditAction.STATE_FORCE_WRITE);
    assertEquals(1, backwards.detail.path("serial").asInt());
    assertEquals(3, backwards.detail.path("previousSerial").asInt());
    assertFalse(backwards.detail.path("lineageChanged").asBoolean());

    write(id, 9, UUID.randomUUID().toString(), true).then().statusCode(201);
    List<AuditEvent> forced = AuditEvents.of(AuditAction.STATE_FORCE_WRITE);
    assertEquals(2, forced.size());
    assertTrue(forced.get(1).detail.path("lineageChanged").asBoolean());

    // Safe delete refuses a locked workspace and records nothing.
    as(TOKEN).post(TFE + "workspaces/" + id + "/actions/safe-delete").then().statusCode(409);
    assertTrue(AuditEvents.of(AuditAction.STACK_DELETE).isEmpty());
    as(TOKEN).delete(TFE + "workspaces/" + id).then().statusCode(204);
    AuditEvent delete = AuditEvents.only(AuditAction.STACK_DELETE);
    assertEquals(AuditEvent.TargetKind.workspace, delete.targetKind);
    assertTrue(delete.detail.path("force").asBoolean());
  }

  @Test
  void terraformProjectsMovesAndRepositoryLinksAreRecorded() {
    db.seedOwner(ORG, TOKEN);
    String id = createWorkspace("mover");
    String fallback =
        as(TOKEN)
            .get(TFE + "workspaces/" + id)
            .then()
            .statusCode(200)
            .extract()
            .path("data.relationships.project.data.id");
    String project =
        as(TOKEN)
            .contentType("application/vnd.api+json")
            .body(TerraformStates.project("net"))
            .post(TFE + "organizations/" + ORG + "/projects")
            .then()
            .statusCode(201)
            .extract()
            .path("data.id");
    AuditEvent created = AuditEvents.only(AuditAction.PROJECT_CREATE);
    assertEquals("net", created.targetName);

    as(TOKEN)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.project("network"))
        .patch(TFE + "projects/" + project)
        .then()
        .statusCode(200);
    AuditEvent renamed = AuditEvents.only(AuditAction.PROJECT_RENAME);
    assertEquals("net", renamed.detail.path("from").asText());
    assertEquals("network", renamed.detail.path("to").asText());

    as(TOKEN)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.moveTo(project))
        .patch(TFE + "workspaces/" + id)
        .then()
        .statusCode(200);
    AuditEvent moved = AuditEvents.only(AuditAction.WORKSPACE_MOVE);
    assertEquals("default", moved.detail.path("from").asText());
    assertEquals("network", moved.detail.path("to").asText());

    UUID stackId = TofuIds.parseWorkspace(id).orElseThrow();
    repositories.link(stackId, null, "acme/infra", "net");
    repositories.link(stackId, null, "acme/infra", "net");
    AuditEvent linked = AuditEvents.only(AuditAction.REPOSITORY_SET);
    assertEquals("acme/infra", linked.detail.path("repository").asText());
    repositories.unlink(stackId);
    repositories.unlink(stackId);
    assertEquals(
        "acme/infra",
        AuditEvents.only(AuditAction.REPOSITORY_CLEAR).detail.path("repository").asText());

    as(TOKEN).delete(TFE + "workspaces/" + id).then().statusCode(204);
    as(TOKEN).delete(TFE + "projects/" + fallback).then().statusCode(409);
    assertTrue(AuditEvents.of(AuditAction.PROJECT_DELETE).isEmpty());
    as(TOKEN).delete(TFE + "projects/" + project).then().statusCode(204);
    assertEquals("network", AuditEvents.only(AuditAction.PROJECT_DELETE).targetName);
  }

  private String createWorkspace(String name) {
    return as(TOKEN)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.workspace(name))
        .post(TFE + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201)
        .extract()
        .path("data.id");
  }

  private static void lock(String token, String id) {
    as(token).post(TFE + "workspaces/" + id + "/actions/lock").then().statusCode(200);
  }

  private static io.restassured.response.Response write(
      String id, int serial, String lineage, boolean force) {
    return as(TOKEN)
        .contentType("application/vnd.api+json")
        .body(TerraformStates.stateVersion(serial, lineage, force))
        .post(TFE + "workspaces/" + id + "/state-versions");
  }

  private static RequestSpecification pulumi() {
    return given().header("Authorization", "token " + TOKEN).when();
  }

  private static RequestSpecification as(String token) {
    return given().header("Authorization", "Bearer " + token).when();
  }
}
