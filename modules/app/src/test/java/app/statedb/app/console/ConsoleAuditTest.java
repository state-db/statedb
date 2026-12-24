package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.audit.AccessRows;
import app.statedb.app.audit.AuditEvents;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.auth.CliTokenMinter;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.stack.StackImporter;
import app.statedb.persistence.tofu.TofuWorkspaceCreator;
import app.statedb.persistence.tofu.TofuWorkspaceLock;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Console actions and break-glass sign-in are recorded with their actor and client. */
@QuarkusTest
class ConsoleAuditTest extends DatabaseTest {

  private static final String ORG = "audit-console";

  @Inject TofuWorkspaceCreator workspaces;
  @Inject TofuWorkspaceLock locks;
  @Inject StackImporter importer;
  @Inject CliTokenMinter minter;

  @Test
  void breakGlassSignInsAreRecorded() {
    login("wrong-password").statusCode(401);
    login(PASSWORD).statusCode(200);

    List<AuditEvent> logins = AuditEvents.of(AuditAction.BREAK_GLASS_LOGIN);
    assertEquals(2, logins.size());
    assertEquals(AuditEvent.Outcome.denied, logins.get(0).outcome);
    assertNull(logins.get(0).actorUserId);
    assertEquals(AuditEvent.Outcome.succeeded, logins.get(1).outcome);
    assertNotNull(logins.get(1).actorUserId);
    assertEquals("break_glass", logins.get(1).actorCredential);
    assertEquals(AuditEvent.TargetKind.site, logins.get(1).targetKind);
    assertNotNull(logins.get(1).clientIp);
  }

  @Test
  void consoleExportAndLockBreakAreRecorded() {
    RequestSpecification admin = admin();
    UUID exported = db.seedStack(ORG, "app", "dev").stackId();
    ObjectNode deployment = JsonNodeFactory.instance.objectNode();
    deployment.putArray("resources");
    deployment.putArray("pending_operations");
    requiringNew().run(() -> importer.importDeployment(exported, null, null, deployment));
    // Stack pages show only the workspaces of the viewer's organizations.
    requiringNew()
        .run(
            () -> {
              OrgMember member = new OrgMember();
              member.orgId = orgId();
              member.userId =
                  User.<User>find(
                          "iss = ?1 and sub = ?2",
                          BootstrapProvisioner.BOOTSTRAP_ISS,
                          BootstrapProvisioner.BOOTSTRAP_SUB)
                      .singleResult()
                      .id;
              member.role = OrgMember.Role.member;
              member.persist();
            });
    admin.get("/api/workspaces/" + ORG + "/app/dev/export").then().statusCode(200);
    DataAccess export = AccessRows.only(DataAccessAction.STATE_EXPORT);
    assertEquals("console", export.detail.path("via").path(0).asText());
    assertEquals("break_glass", export.actorCredential);
    assertNull(export.actorTokenId);

    UUID holder = requiringNew().call(() -> user("tf-holder").id);
    UUID stackId =
        requiringNew()
            .call(() -> workspaces.create(orgId(), ORG, null, "net", StackScope.ALL).stackId());
    locks.lock(stackId, holder);
    String lockId =
        admin().get("/api/admin/locks").then().statusCode(200).extract().path("[0].lockId");
    admin()
        .queryParam("lockId", lockId)
        .delete("/api/admin/stacks/" + ORG + "/-/net/lock")
        .then()
        .statusCode(204);
    AuditEvent unlock = AuditEvents.only(AuditAction.LOCK_FORCE_UNLOCK);
    assertEquals(stackId, unlock.targetId);
    assertEquals(TofuWorkspaceLock.holder(holder), unlock.detail.path("lockedBy").asText());
  }

  @Test
  void organizationsServiceTokensAndMembershipsAreRecorded() {
    String orgId =
        admin()
            .contentType("application/json")
            .body(Map.of("name", ORG, "displayName", "Audit console"))
            .post("/api/admin/orgs")
            .then()
            .statusCode(200)
            .extract()
            .path("id");
    assertEquals(ORG, AuditEvents.only(AuditAction.ORG_CREATE).targetName);

    io.restassured.path.json.JsonPath created =
        admin()
            .contentType("application/json")
            .body(
                Map.of(
                    "name", "ci-preview",
                    "expiresInDays", 30,
                    "accessProfile", "preview",
                    "stackScope", "only",
                    "stackPatterns", List.of("net/*")))
            .post("/api/orgs/" + ORG + "/service-accounts")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath();
    String accountId = created.getString("id");
    AuditEvent minted = AuditEvents.only(AuditAction.TOKEN_CREATE);
    assertEquals("ci-preview", minted.targetName);
    assertEquals("preview", minted.detail.path("accessProfile").asText());
    assertEquals("only", minted.detail.path("stackScope").asText());
    assertEquals("net/*", minted.detail.path("stackPatterns").asText());
    assertFalse(minted.detail.toString().contains(created.getString("token")));

    admin().delete("/api/orgs/" + ORG + "/service-accounts/" + accountId).then().statusCode(204);
    admin().delete("/api/orgs/" + ORG + "/service-accounts/" + accountId).then().statusCode(204);
    assertEquals(minted.targetId, AuditEvents.only(AuditAction.TOKEN_REVOKE).targetId);

    UUID userId = requiringNew().call(() -> user("audit-dev").id);
    admin()
        .contentType("application/json")
        .body(Map.of("userId", userId.toString(), "role", "viewer"))
        .post("/api/orgs/" + ORG + "/members")
        .then()
        .statusCode(200);
    admin()
        .contentType("application/json")
        .body(Map.of("userId", userId.toString(), "role", "member"))
        .patch("/api/orgs/" + ORG + "/members")
        .then()
        .statusCode(200);
    admin()
        .queryParam("userId", userId.toString())
        .delete("/api/orgs/" + ORG + "/members")
        .then()
        .statusCode(200);
    assertEquals("viewer", AuditEvents.only(AuditAction.MEMBER_ADD).detail.path("role").asText());
    AuditEvent role = AuditEvents.only(AuditAction.MEMBER_ROLE_CHANGE);
    assertEquals("viewer", role.detail.path("from").asText());
    assertEquals("member", role.detail.path("to").asText());
    AuditEvent removed = AuditEvents.only(AuditAction.MEMBER_REMOVE);
    assertEquals(userId, removed.targetId);
    assertEquals("audit-dev@example.com", removed.targetName);

    admin().delete("/api/admin/orgs/" + orgId).then().statusCode(200);
    AuditEvent deleted = AuditEvents.only(AuditAction.ORG_DELETE);
    assertEquals(UUID.fromString(orgId), deleted.orgId);
    assertTrue(AuditEvents.all().stream().allMatch(e -> e.actorUserId != null));
  }

  @Test
  void personalCliTokensAreRecordedWithoutTheirValue() {
    RequestSpecification admin = admin();
    CliTokenMinter.MintedCliToken token =
        minter.mint(
            BootstrapProvisioner.BOOTSTRAP_ISS, BootstrapProvisioner.BOOTSTRAP_SUB, "laptop");

    AuditEvent created = AuditEvents.only(AuditAction.TOKEN_CREATE);
    assertEquals(token.id(), created.targetId);
    assertEquals("laptop", created.targetName);
    assertNull(created.orgId);
    assertEquals("break_glass", created.actorCredential);
    assertEquals("oidc", created.detail.path("kind").asText());
    assertEquals(token.expiresAt().toString(), created.detail.path("expiresAt").asText());
    assertFalse(created.detail.toString().contains(token.rawToken()));

    admin.delete("/api/tokens/" + token.id()).then().statusCode(204);
    AuditEvent revoked = AuditEvents.only(AuditAction.TOKEN_REVOKE);
    assertEquals(token.id(), revoked.targetId);
    assertEquals("laptop", revoked.targetName);
    assertEquals(created.actorUserId, revoked.actorUserId);
    assertFalse(revoked.detail.toString().contains(token.rawToken()));
  }

  private static RequestSpecification admin() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    return given().cookie(COOKIE, cookie).when();
  }

  private static UUID orgId() {
    return Organization.<Organization>find("name", ORG).singleResult().id;
  }

  private static User user(String sub) {
    User user = new User();
    user.iss = "https://idp.example";
    user.sub = sub;
    user.email = sub + "@example.com";
    user.displayName = sub;
    user.persist();
    return user;
  }
}
