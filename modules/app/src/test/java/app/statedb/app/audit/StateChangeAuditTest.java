package app.statedb.app.audit;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TestDb;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** State imports, update cancels, and stack renames and deletes. */
@QuarkusTest
class StateChangeAuditTest extends DatabaseTest {

  private static final String ORG = "audit-changes";
  private static final String TOKEN = "audit-changes-token";
  private static final String STACKS = "/pulumi/api/stacks/" + ORG + "/app/";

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

  private static RequestSpecification pulumi() {
    return given().header("Authorization", "token " + TOKEN).when();
  }
}
