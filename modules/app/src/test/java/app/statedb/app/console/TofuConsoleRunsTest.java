package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.app.TerraformStates;
import app.statedb.persistence.bootstrap.BootstrapProvisioner;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The console's handling of Terraform workspaces. */
@QuarkusTest
class TofuConsoleRunsTest extends DatabaseTest {

  private static final String ORG = "tf-console";
  private static final String TOKEN = "tf-console-token";
  private static final String API = "/tfe/api/v2/";
  private static final String LINEAGE = "0b7a8c4e-2f1d-4e5a-9c3b-7d6e5f4a3b2c";

  private String cookie;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
    cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    // Stack pages list only the workspaces of the viewer's organizations.
    requiringNew()
        .run(
            () -> {
              OrgMember member = new OrgMember();
              member.orgId = Organization.<Organization>find("name", ORG).singleResult().id;
              member.userId =
                  User.<User>find(
                          "iss = ?1 and sub = ?2",
                          BootstrapProvisioner.BOOTSTRAP_ISS,
                          BootstrapProvisioner.BOOTSTRAP_SUB)
                      .singleResult()
                      .id;
              member.role = OrgMember.Role.member;
              member.persistAndFlush();
            });
  }

  @Test
  void theConsoleDeletesAnEmptyWorkspaceButNotOneWithState() throws Exception {
    String workspace = createWorkspace();
    String path = "/api/pulumi/stacks/" + ORG + "/-/net";
    write(workspace, state(1, "fond-cat", "old-key", "hunter1", false));
    console()
        .delete(path)
        .then()
        .statusCode(400)
        .body("message", equalTo("workspace is not empty"));

    String empty = "idle";
    api()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", empty))))
        .post(API + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);
    console().delete("/api/pulumi/stacks/" + ORG + "/-/" + empty).then().statusCode(204);
    console().get("/api/workspaces/" + ORG + "/-/" + empty).then().statusCode(404);
  }

  @Test
  void loginReadsTheTokensUser() {
    JsonPath account =
        JsonPath.from(
            given()
                .header("Authorization", "Bearer " + TOKEN)
                .get(API + "account/details")
                .then()
                .statusCode(200)
                .extract()
                .asString());
    assertEquals("users", account.getString("data.type"));
    assertFalse(account.getString("data.attributes.username").isBlank());
    assertTrue(account.getBoolean("data.attributes.is-service-account"));

    given()
        .header("Authorization", "Bearer wrong")
        .get(API + "account/details")
        .then()
        .statusCode(401);
  }

  private RequestSpecification console() {
    return given().cookie(COOKIE, cookie).when();
  }

  private static String createWorkspace() {
    return JsonPath.from(
            api()
                .contentType("application/vnd.api+json")
                .body(
                    Map.of(
                        "data", Map.of("type", "workspaces", "attributes", Map.of("name", "net"))))
                .post(API + "organizations/" + ORG + "/workspaces")
                .then()
                .statusCode(201)
                .extract()
                .asString())
        .getString("data.id");
  }

  private static void write(String workspace, byte[] state) throws Exception {
    lock(workspace);
    upload(workspace, state);
    unlock(workspace);
  }

  private static void lock(String workspace) {
    api().post(API + "workspaces/" + workspace + "/actions/lock").then().statusCode(200);
  }

  private static void unlock(String workspace) {
    api().post(API + "workspaces/" + workspace + "/actions/unlock").then().statusCode(200);
  }

  private static void upload(String workspace, byte[] state) throws Exception {
    upload(workspace, state, false);
  }

  private static void upload(String workspace, byte[] state, boolean force) throws Exception {
    JsonPath parsed = JsonPath.from(new String(state, StandardCharsets.UTF_8));
    api()
        .contentType("application/vnd.api+json")
        .header("User-Agent", "OpenTofu/1.9.0")
        .header("Terraform-Version", "1.9.0")
        .body(
            TerraformStates.stateVersion(state, parsed.getInt("serial"), LINEAGE, force, Map.of()))
        .post(API + "workspaces/" + workspace + "/state-versions")
        .then()
        .statusCode(201);
  }

  private static RequestSpecification api() {
    return given().header("Authorization", "Bearer " + TOKEN);
  }

  private static byte[] state(int serial, String pet, String key, String password, boolean extra) {
    String extraResource =
        extra
            ? """
            ,{
              "mode": "managed", "type": "random_pet", "name": "extra",
              "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
              "instances": [{"schema_version": 0, "attributes": {"id": "new-pet"}}]
            }\
            """
            : "";
    return ("""
    {
      "version": 4,
      "terraform_version": "1.9.0",
      "serial": %d,
      "lineage": "%s",
      "outputs": {
        "endpoint": {"value": "https://example.test", "type": "string"},
        "password": {"value": "%s", "type": "string", "sensitive": true}
      },
      "resources": [
        {
          "mode": "managed", "type": "random_pet", "name": "name",
          "provider": "provider[\\"registry.opentofu.org/hashicorp/random\\"]",
          "instances": [{
            "schema_version": 0,
            "attributes": {"id": "%s", "key": "%s"},
            "sensitive_attributes": [[{"type": "get_attr", "value": "key"}]]
          }]
        }%s
      ]
    }
    """)
        .formatted(serial, LINEAGE, password, pet, key, extraResource)
        .getBytes(StandardCharsets.UTF_8);
  }
}
