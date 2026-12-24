package app.statedb.app.tofu;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Each CLI's API resolves only its own kind of workspace, for reads and for state writes. */
@QuarkusTest
class WorkspaceKindIsolationTest extends DatabaseTest {

  private static final String ORG = "kind-org";
  private static final String TOKEN = "kind-token";
  private static final String TFE = "/tfe/api/v2/";
  private static final String PULUMI = "/pulumi/api/stacks/" + ORG + "/default/";

  @Inject TofuWorkspaceLookup tofuWorkspaces;

  @Inject StackRefResolver resolver;

  @BeforeEach
  void seed() {
    db.seedOwner(ORG, TOKEN);
  }

  @Test
  void thePulumiApiDoesNotResolveATerraformWorkspace() {
    tfe()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", "net"))))
        .post(TFE + "organizations/" + ORG + "/workspaces")
        .then()
        .statusCode(201);

    pulumi().get(PULUMI + "net").then().statusCode(404);
    pulumi().get(PULUMI + "net/export").then().statusCode(404);
    pulumi().get(PULUMI + "net/updates").then().statusCode(404);
    pulumi()
        .contentType("application/json")
        .body(Map.of("version", 3, "deployment", Map.of("resources", List.of())))
        .post(PULUMI + "net/import")
        .then()
        .statusCode(404);
    pulumi()
        .contentType("application/json")
        .body(Map.of())
        .post(PULUMI + "net/update")
        .then()
        .statusCode(404);
    pulumi().delete(PULUMI + "net").then().statusCode(404);

    tfe().get(TFE + "organizations/" + ORG + "/workspaces/net").then().statusCode(200);
  }

  @Test
  void aProjectNameBelongsToOneKind() {
    createPulumiStack("network").statusCode(200);
    createTerraformProject("network").statusCode(422).body(containsString("Pulumi project"));

    createTerraformProject("edge").statusCode(201);
    createPulumiStack("edge").statusCode(400).body(containsString("Terraform project"));
  }

  @Test
  void aPulumiProjectReleasesItsNameWithItsLastStack() {
    createPulumiStack("network").statusCode(200);
    createPulumiStack("default").statusCode(200);
    pulumi().delete("/pulumi/api/stacks/" + ORG + "/network/dev").then().statusCode(200);
    pulumi().delete("/pulumi/api/stacks/" + ORG + "/default/dev").then().statusCode(200);

    createTerraformProject("network").statusCode(201);
    tfe()
        .get(TFE + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(200)
        .body("data.attributes.name", equalTo(List.of("default", "network")));
  }

  @Test
  void aStackAndAWorkspaceOfTheSameNameResolveSeparately() {
    createPulumiStack("network").statusCode(200);
    createWorkspace("dev").statusCode(201);

    pulumi().get("/pulumi/api/stacks/" + ORG + "/network/dev").then().statusCode(200);
    pulumi().get("/pulumi/api/stacks/" + ORG + "/-/dev").then().statusCode(404);
    tfe().get(TFE + "organizations/" + ORG + "/workspaces/dev").then().statusCode(200);
    requiringNew()
        .run(
            () -> {
              StackRef pulumiStack = resolver.resolve(ORG, "network", "dev").orElseThrow();
              StackRef workspace = resolver.resolve(ORG, "-", "dev").orElseThrow();
              if (pulumiStack.stackId().equals(workspace.stackId())
                  || pulumiStack.kind() != Workspace.Kind.pulumi
                  || workspace.kind() != Workspace.Kind.tofu) {
                throw new AssertionError("the two kinds resolved to the same stack");
              }
            });
  }

  @Test
  void aPulumiProjectNamedDefaultLeavesTerraformItsOwnDefault() {
    createPulumiStack("default").statusCode(200);
    createWorkspace("net").statusCode(201);

    tfe()
        .get(TFE + "organizations/" + ORG + "/projects")
        .then()
        .statusCode(200)
        .body("data.attributes.name", equalTo(List.of("default-terraform")));
    pulumi().get("/pulumi/api/stacks/" + ORG + "/default/dev").then().statusCode(200);
  }

  private static ValidatableResponse createPulumiStack(String project) {
    return pulumi()
        .contentType("application/json")
        .body(Map.of("stackName", "dev"))
        .post("/pulumi/api/stacks/" + ORG + "/" + project)
        .then();
  }

  private static ValidatableResponse createWorkspace(String name) {
    return tfe()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "workspaces", "attributes", Map.of("name", name))))
        .post(TFE + "organizations/" + ORG + "/workspaces")
        .then();
  }

  private static ValidatableResponse createTerraformProject(String name) {
    return tfe()
        .contentType("application/vnd.api+json")
        .body(Map.of("data", Map.of("type", "projects", "attributes", Map.of("name", name))))
        .post(TFE + "organizations/" + ORG + "/projects")
        .then();
  }

  @Test
  void dashIsReservedAsAPulumiProjectName() {
    pulumi()
        .contentType("application/json")
        .body(Map.of("stackName", "dev"))
        .post("/pulumi/api/stacks/" + ORG + "/-")
        .then()
        .statusCode(400)
        .body(containsString("reserved"));
  }

  @Test
  void theTerraformApiDoesNotResolveAPulumiStack() {
    StackRef stack = db.seedStack(ORG, "default", "app");
    String id = "ws-" + stack.stackId();
    byte[] state = TofuCloudBackendContractTest.state(1);

    tfe().get(TFE + "organizations/" + ORG + "/workspaces/app").then().statusCode(404);
    tfe().get(TFE + "workspaces/" + id).then().statusCode(404);
    tfe().get(TFE + "workspaces/" + id + "/current-state-version").then().statusCode(404);
    tfe().post(TFE + "workspaces/" + id + "/actions/lock").then().statusCode(404);
    tfe()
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
                        1,
                        "lineage",
                        "6f1c2c1e-1d8a-4a3b-9f3e-0c7d1f2a3b4c",
                        "md5",
                        "0".repeat(32),
                        "state",
                        Base64.getEncoder().encodeToString(state)))))
        .post(TFE + "workspaces/" + id + "/state-versions")
        .then()
        .statusCode(404);
    tfe().post(TFE + "workspaces/" + id + "/actions/safe-delete").then().statusCode(404);
    tfe().delete(TFE + "workspaces/" + id).then().statusCode(404);
    tfe().delete(TFE + "organizations/" + ORG + "/workspaces/app").then().statusCode(404);

    pulumi().get(PULUMI + "app").then().statusCode(200);
    requiringNew()
        .run(
            () -> {
              if (tofuWorkspaces.byStackId(stack.stackId()).isPresent()) {
                throw new AssertionError("a Pulumi stack resolved as a Terraform workspace");
              }
            });
  }

  private static RequestSpecification pulumi() {
    return given().header("Authorization", "token " + TOKEN).when();
  }

  private static RequestSpecification tfe() {
    return given().header("Authorization", "Bearer " + TOKEN).when();
  }
}
