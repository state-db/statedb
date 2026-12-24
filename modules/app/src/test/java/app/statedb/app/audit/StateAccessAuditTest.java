package app.statedb.app.audit;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.app.TestDb;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessAction;
import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Every state and secret read is recorded, whatever client or run makes it. */
@QuarkusTest
class StateAccessAuditTest extends DatabaseTest {

  private static final String ORG = "audit-reads";
  private static final String TOKEN = "audit-reads-token";
  private static final String STACK = "/pulumi/api/stacks/" + ORG + "/app/dev";
  private static final String TFE = "/tfe/api/v2/";

  @Test
  void pulumiExportsAreRecordedWhateverTheUserAgentClaims() throws Exception {
    TestDb.SeededStackOwner owner = db.seedOwnerWithStack(ORG, TOKEN, "app", "dev");
    AccessRows.awaitFreshBucket(em);

    pulumi("up").get(STACK + "/export").then().statusCode(200);
    pulumi("preview").get(STACK + "/export").then().statusCode(200);
    given().header("Authorization", "token " + TOKEN).get(STACK + "/export").then().statusCode(200);
    pulumi("stack-export").get(STACK + "/export").then().statusCode(200);

    DataAccess export = AccessRows.only(DataAccessAction.STATE_EXPORT);
    assertEquals(4, export.requestCount);
    assertEquals(0, export.itemCount);
    assertEquals(owner.orgId(), export.orgId);
    assertEquals(ORG, export.orgName);
    assertEquals(AuditEvent.TargetKind.stack, export.targetKind);
    assertEquals(owner.stack().stackId(), export.targetId);
    assertEquals("app/dev", export.targetName);
    assertEquals(owner.userId(), export.actorUserId);
    assertNotNull(export.actorTokenId);
    assertEquals("service_account_token", export.actorCredential);
    assertEquals(1, export.clientIps.size());
    assertEquals(userAgent("stack-export"), export.lastUserAgent);
    assertEquals(List.of("api"), texts(export.detail.path("via")));
    assertTrue(export.firstSeenAt.compareTo(export.lastSeenAt) <= 0);
    assertTrue(AuditEvents.all().isEmpty());
  }

  @Test
  void pulumiSecretDecryptionCountsEachValueAfterItSucceeds() throws Exception {
    db.seedOwnerWithStack(ORG, TOKEN, "app", "dev");
    String first = encrypt("hunter2");
    String second = encrypt("swordfish");
    AccessRows.awaitFreshBucket(em);

    pulumi("up")
        .contentType("application/json")
        .body(Map.of("ciphertexts", List.of(first, second)))
        .post(STACK + "/batch-decrypt")
        .then()
        .statusCode(200);
    pulumi("config-get")
        .contentType("application/json")
        .body(Map.of("ciphertext", first))
        .post(STACK + "/decrypt")
        .then()
        .statusCode(200);
    pulumi("config-get")
        .contentType("application/json")
        .body(Map.of("ciphertext", "v1:not-a-ciphertext"))
        .post(STACK + "/decrypt")
        .then()
        .statusCode(greaterThanOrEqualTo(400));

    DataAccess decrypt = AccessRows.only(DataAccessAction.SECRETS_DECRYPT);
    assertEquals(2, decrypt.requestCount);
    assertEquals(3, decrypt.itemCount);
    assertFalse(decrypt.detail.toString().contains("hunter2"));
    assertFalse(decrypt.detail.toString().contains("swordfish"));
  }

  @Test
  void terraformDownloadsByTheLockHolderAndSensitiveOutputReadsAreRecorded() throws Exception {
    db.seedOwner(ORG, TOKEN);
    String id =
        JsonPath.from(
                tfe()
                    .contentType("application/vnd.api+json")
                    .body(TerraformStates.workspace("net"))
                    .post(TFE + "organizations/" + ORG + "/workspaces")
                    .then()
                    .statusCode(201)
                    .extract()
                    .asString())
            .getString("data.id");
    tfe().post(TFE + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    tfe()
        .contentType("application/vnd.api+json")
        .body(TerraformStates.stateVersion(1, TerraformStates.LINEAGE, false))
        .post(TFE + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(201);
    tfe().post(TFE + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
    String download =
        tfe()
            .get(TFE + "workspaces/" + id + "/current-state-version")
            .then()
            .statusCode(200)
            .extract()
            .path("data.attributes.hosted-state-download-url");
    String downloadPath = java.net.URI.create(download).getRawPath();
    AccessRows.awaitFreshBucket(em);

    tfe().post(TFE + "workspaces/" + id + "/actions/lock").then().statusCode(200);
    tfe().get(downloadPath).then().statusCode(200);
    tfe().post(TFE + "workspaces/" + id + "/actions/unlock").then().statusCode(200);
    tfe().get(downloadPath).then().statusCode(200);

    DataAccess downloads = AccessRows.only(DataAccessAction.STATE_DOWNLOAD);
    assertEquals(2, downloads.requestCount);
    assertEquals(AuditEvent.TargetKind.workspace, downloads.targetKind);
    assertEquals("net", downloads.targetName);
    assertEquals(List.of("1"), texts(downloads.detail.path("serials")));

    List<Map<String, Object>> outputs =
        tfe()
            .get(TFE + "workspaces/" + id + "/current-state-version-outputs")
            .then()
            .statusCode(200)
            .extract()
            .path("data");
    for (Map<String, Object> output : outputs) {
      tfe().get(TFE + "state-version-outputs/" + output.get("id")).then().statusCode(200);
    }
    DataAccess sensitive = AccessRows.only(DataAccessAction.OUTPUT_READ_SENSITIVE);
    assertEquals(2, sensitive.requestCount);
    assertEquals(2, sensitive.itemCount);
    assertEquals(Set.of("password", "token"), Set.copyOf(texts(sensitive.detail.path("outputs"))));
    assertEquals(1, sensitive.detail.path("stateVersions").size());
    assertFalse(sensitive.detail.toString().contains("hunter2"));
    assertFalse(sensitive.detail.toString().contains("swordfish"));
  }

  private static List<String> texts(JsonNode list) {
    List<String> out = new ArrayList<>();
    list.forEach(value -> out.add(value.asText()));
    return out;
  }

  private static String encrypt(String plaintext) {
    return pulumi("up")
        .contentType("application/json")
        .body(Map.of("plaintext", plaintext))
        .post(STACK + "/encrypt")
        .then()
        .statusCode(200)
        .extract()
        .path("ciphertext");
  }

  private static String userAgent(String command) {
    return "pulumi-cli/1 (v3.259.0; linux; cmd=" + command + ")";
  }

  private static RequestSpecification pulumi(String command) {
    return given()
        .header("Authorization", "token " + TOKEN)
        .header("User-Agent", userAgent(command))
        .when();
  }

  private static RequestSpecification tfe() {
    return given().header("Authorization", "Bearer " + TOKEN).when();
  }
}
