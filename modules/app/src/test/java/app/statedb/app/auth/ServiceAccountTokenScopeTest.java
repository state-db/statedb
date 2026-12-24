package app.statedb.app.auth;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.notNullValue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import app.statedb.persistence.identity.ServiceAccountCreator;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Service-account tokens narrowed when minted. */
@QuarkusTest
class ServiceAccountTokenScopeTest extends DatabaseTest {

  private static final String ORG = "scoped-ci";
  private static final String OWNER_TOKEN = "scoped-ci-owner";
  private static final String PULUMI = "/pulumi/api/stacks/" + ORG + "/app/";

  @Inject ServiceAccountCreator creator;

  private UUID orgId;

  @BeforeEach
  void seed() {
    orgId = db.seedOwner(ORG, OWNER_TOKEN).orgId();
    db.seedStack(ORG, "app", "dev");
    db.seedStack(ORG, "app", "prod");
  }

  @Test
  void aPulumiTokenReachesOnlyTheStacksItsScopeIncludes() {
    String token = token(AccessProfile.stack_lifecycle, Mode.except, "prod", "*-prod");

    pulumi(token).get(PULUMI + "dev").then().statusCode(200);
    startUpdate(token, "dev", "update").statusCode(200).body("updateID", notNullValue());
    pulumi(token).get(PULUMI + "prod").then().statusCode(404);
    startUpdate(token, "prod", "update").statusCode(404);
    pulumi(token)
        .get("/pulumi/api/user/stacks")
        .then()
        .statusCode(200)
        .body("stacks.stackName", containsInAnyOrder("dev"));

    // A hidden name is refused before the uniqueness check, so its existence does not leak.
    createStack(token, "prod").statusCode(403);
    createStack(token, "staging").statusCode(200);

    String unscoped =
        requiringNew().call(() -> creator.create(orgId, "legacy", 30, null).rawToken());
    pulumi(unscoped).get(PULUMI + "prod").then().statusCode(200);
  }

  @Test
  void aPreviewTokenRunsAPulumiPreviewButCannotUpdate() {
    String token = token(AccessProfile.preview, Mode.all);

    String updateId =
        startUpdate(token, "dev", "preview").statusCode(200).extract().path("updateID");
    String lease = lease(token, updateId).statusCode(200).extract().path("token");
    given()
        .header("Authorization", "update-token " + lease)
        .contentType("application/json")
        .body(Map.of("status", "succeeded"))
        .post(PULUMI + "dev/update/" + updateId + "/complete")
        .then()
        .statusCode(200);
    pulumi(token)
        .contentType("application/json")
        .body(Map.of("plaintext", "hunter2"))
        .post(PULUMI + "dev/encrypt")
        .then()
        .statusCode(200);

    startUpdate(token, "dev", "update").statusCode(403);
    startUpdate(token, "dev", "refresh").statusCode(403);
    startUpdate(token, "dev", "destroy").statusCode(403);
    createStack(token, "staging").statusCode(403);

    // A preview token cannot lease an update it did not start, even a preview.
    String deploy = token(AccessProfile.deploy, Mode.all);
    String other = startUpdate(deploy, "dev", "preview").statusCode(200).extract().path("updateID");
    lease(token, other).statusCode(403);
    String real = startUpdate(deploy, "dev", "update").statusCode(200).extract().path("updateID");
    lease(token, real).statusCode(403);
  }

  // --- helpers ---

  private String token(AccessProfile profile, Mode mode, String... patterns) {
    StackScope scope = StackScope.parse(mode, List.of(patterns));
    return requiringNew()
        .call(() -> creator.create(orgId, "ci-" + profile, 30, profile, scope, null).rawToken());
  }

  private static ValidatableResponse startUpdate(String token, String stack, String kind) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("name", "app", "runtime", "yaml", "config", Map.of()))
        .post(PULUMI + stack + "/" + kind)
        .then();
  }

  private static ValidatableResponse lease(String token, String updateId) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("journalVersion", 1))
        .post(PULUMI + "dev/update/" + updateId)
        .then();
  }

  private static ValidatableResponse createStack(String token, String stack) {
    return pulumi(token)
        .contentType("application/json")
        .body(Map.of("stackName", stack))
        .post("/pulumi/api/stacks/" + ORG + "/app")
        .then();
  }

  private static RequestSpecification pulumi(String token) {
    return given().header("Authorization", "token " + token);
  }
}
