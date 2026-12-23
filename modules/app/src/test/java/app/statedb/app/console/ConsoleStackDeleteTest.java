package app.statedb.app.console;

import static app.statedb.app.console.OidcConsoleSessionFixture.loginAs;
import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static io.restassured.RestAssured.given;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.stack.Snapshot;
import app.statedb.persistence.stack.StackState;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.http.Cookie;
import io.restassured.specification.RequestSpecification;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The console's stack delete route: {@code DELETE /api/pulumi/stacks/{org}/{project}/{stack}}. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
class ConsoleStackDeleteTest extends DatabaseTest {

  private static final String ORG = "stack-delete-org";
  private static final String PATH = "/api/pulumi/stacks/" + ORG + "/shop/dev";
  private static final String WORKSPACE = "/api/workspaces/" + ORG + "/shop/dev";

  @Test
  void anOwnerDeletesAnEmptyStack() {
    db.seedStack(ORG, "shop", "dev");
    Cookie session = loginAs(ORG, OrgMember.Role.owner);

    as(session).delete(PATH).then().statusCode(204);
    as(session).get(WORKSPACE).then().statusCode(404);
  }

  @Test
  void aStackWithResourcesIsRefused() {
    UUID stackId = db.seedStack(ORG, "shop", "dev").stackId();
    snapshotWithBucket(stackId);
    Cookie session = loginAs(ORG, OrgMember.Role.owner);

    as(session).delete(PATH).then().statusCode(409);
    as(session).get(WORKSPACE).then().statusCode(200);
  }

  @Test
  void aViewerCannotDeleteAStack() {
    db.seedStack(ORG, "shop", "dev");
    Cookie session = loginAs(ORG, OrgMember.Role.viewer);

    as(session).delete(PATH).then().statusCode(403);
    as(session).get(WORKSPACE).then().statusCode(200);
  }

  private static RequestSpecification as(Cookie session) {
    return given().cookie(session.getName(), session.getValue());
  }

  private static void snapshotWithBucket(UUID stackId) {
    requiringNew()
        .run(
            () -> {
              ArrayNode resources = JsonNodeFactory.instance.arrayNode();
              resources.add(
                  JsonNodeFactory.instance
                      .objectNode()
                      .put("urn", "urn:pulumi:dev::shop::aws:s3/bucket:Bucket::assets")
                      .put("type", "aws:s3/bucket:Bucket"));

              Snapshot snapshot = new Snapshot();
              snapshot.stackId = stackId;
              snapshot.version = 1;
              snapshot.checkpoint =
                  JsonNodeFactory.instance.objectNode().set("resources", resources);
              snapshot.compactedFromJournalSeq = 0L;
              snapshot.resourceCount = 1;
              snapshot.persist();

              StackState state = StackState.<StackState>find("stackId", stackId).singleResult();
              state.baseSnapshotId = snapshot.id;
              state.baseSnapshotVersion = 1;
            });
  }
}
