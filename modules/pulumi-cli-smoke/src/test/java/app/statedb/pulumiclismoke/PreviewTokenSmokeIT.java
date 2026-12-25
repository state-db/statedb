package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertNotEquals;

import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import app.statedb.persistence.identity.Organization;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;

/** A preview-only service token kept off production, as a pull-request job uses it. */
@QuarkusTest
class PreviewTokenSmokeIT extends PulumiSmokeBase {

  private static final String DEV = ORG + "/recorder-test/dev";
  private static final String PROD = ORG + "/recorder-test/prod";

  @Test
  void previewsWithoutDeployingOrReachingProduction() throws Exception {
    String backendUrl = exposeBackend();
    pulumi = recorderProjectContainer();
    pulumi.start();

    execResult("pulumi login " + backendUrl);
    execResult("pulumi stack init " + PROD);
    execResult("pulumi up --yes --non-interactive --skip-preview");
    execResult("pulumi stack init " + DEV);
    execResult("pulumi up --yes --non-interactive --skip-preview");

    String preview = "PULUMI_ACCESS_TOKEN=" + previewToken() + " ";
    execResult(preview + "pulumi preview --non-interactive --diff --stack " + DEV);

    Container.ExecResult up =
        execAllowingFailure(preview + "pulumi up --yes --non-interactive --stack " + DEV);
    assertNotEquals(0, up.getExitCode(), up::getStdout);

    Container.ExecResult prod =
        execAllowingFailure(preview + "pulumi preview --non-interactive --stack " + PROD);
    assertNotEquals(0, prod.getExitCode(), prod::getStdout);
  }

  private String previewToken() {
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              Organization org = Organization.find("name", ORG).firstResult();
              return serviceAccountCreator
                  .create(
                      org.id,
                      "pr-preview",
                      30,
                      AccessProfile.preview,
                      StackScope.parse(Mode.except, List.of("prod")),
                      null)
                  .rawToken();
            });
  }
}
