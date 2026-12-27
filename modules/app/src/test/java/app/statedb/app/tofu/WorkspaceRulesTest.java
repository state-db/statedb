package app.statedb.app.tofu;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.lock.StackLockedException;
import app.statedb.persistence.stack.PulumiWorkspaceRules;
import app.statedb.persistence.stack.StackDeleter;
import app.statedb.persistence.stack.StackNotEmptyException;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.stack.WorkspaceRulesLookup;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import app.statedb.persistence.tofu.TofuWorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The kind-specific deletion rules for Pulumi stacks and Terraform workspaces. */
@QuarkusTest
class WorkspaceRulesTest extends DatabaseTest {

  private static final String ORG = "rules-org";
  private static final String TOKEN = "rules-token";
  private static final String API = "/tfe/api/v2/";
  private static final String LINEAGE = "6f1c2c1e-1d8a-4a3b-9f3e-0c7d1f2a3b4c";

  @Inject WorkspaceRulesLookup lookup;
  @Inject PulumiWorkspaceRules pulumi;
  @Inject TofuWorkspaceRules tofu;
  @Inject TofuWorkspaceLookup tofuWorkspaces;
  @Inject StackDeleter deleter;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
  }

  @Test
  void resolvesEachKindFromItsWorkspace() {
    StackRef stack = db.seedStack(ORG, "app", "dev");
    StackRef workspace = tofuWorkspace("net");
    assertSame(pulumi, rules(stack));
    assertSame(tofu, rules(workspace));
    assertSame(pulumi, lookup.forKind(Workspace.Kind.pulumi));
    assertSame(tofu, lookup.forKind(Workspace.Kind.tofu));
  }

  @Test
  void aPulumiStackIsLockedOnlyByAnActiveUpdate() {
    StackRef stack = db.seedStack(ORG, "app", "dev");
    assertFalse(requiringNew().call(() -> pulumi.hasResources(stack)));
    assertFalse(pulumi.lockedForDelete(stack, null));

    var update = db.seedActiveUpdate(stack.stackId(), StackUpdate.Kind.UPDATE);
    assertTrue(pulumi.lockedForDelete(stack, update.updateId()));
    assertThrows(StackLockedException.class, () -> deleter.delete(stack, false));
  }

  @Test
  void aTerraformWorkspaceIsLockedByItsWorkspaceLock() {
    StackRef workspace = tofuWorkspace("locked");
    assertFalse(requiringNew().call(() -> tofu.lockedForDelete(workspace, null)));

    api().post(API + "workspaces/" + id(workspace) + "/actions/lock").then().statusCode(200);
    assertTrue(requiringNew().call(() -> tofu.lockedForDelete(workspace, null)));
    assertThrows(StackLockedException.class, () -> deleter.delete(workspace, false));
  }

  @Test
  void aTerraformWorkspaceHasResourcesWhenItsStateCountsSome() {
    StackRef workspace = tofuWorkspace("counted");
    assertFalse(requiringNew().call(() -> tofu.hasResources(workspace)));

    write(workspace, TofuCloudBackendContractTest.state(1), 1);
    assertTrue(requiringNew().call(() -> tofu.hasResources(workspace)));
    assertThrows(StackNotEmptyException.class, () -> deleter.delete(workspace, false));
  }

  @Test
  void encryptedTerraformStateIsDeletedOnlyByForce() {
    StackRef workspace = tofuWorkspace("encrypted");
    write(
        workspace,
        "{\"encrypted_data\":\"AAAA\",\"encryption_version\":\"v0\"}"
            .getBytes(StandardCharsets.UTF_8),
        1);

    assertTrue(requiringNew().call(() -> tofu.hasResources(workspace)));
    assertThrows(StackNotEmptyException.class, () -> deleter.delete(workspace, false));
    deleter.delete(workspace, true);
    assertTrue(requiringNew().call(() -> tofuWorkspaces.byName(ORG, "encrypted")).isEmpty());
  }

  private WorkspaceRules rules(StackRef ref) {
    return requiringNew().call(() -> lookup.forStack(ref));
  }

  private StackRef tofuWorkspace(String name) {
    api()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
        .post(API + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);
    return requiringNew().call(() -> tofuWorkspaces.byName(ORG, name).orElseThrow());
  }

  private static void write(StackRef workspace, byte[] state, int serial) {
    String id = id(workspace);
    api().post(API + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    api()
        .contentType("application/vnd.api+json")
        .body(
            Map.of(
                "data",
                Map.of(
                    "type",
                    "state-versions",
                    "attributes",
                    Map.of(
                        "serial",
                        serial,
                        "lineage",
                        LINEAGE,
                        "md5",
                        md5(state),
                        "state",
                        Base64.getEncoder().encodeToString(state)))))
        .post(API + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    api().post(API + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
  }

  private static String id(StackRef workspace) {
    return "ws-" + workspace.stackId();
  }

  private static RequestSpecification api() {
    return given().header("Authorization", "Bearer " + TOKEN).when();
  }

  private static String md5(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
