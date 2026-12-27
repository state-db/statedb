package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import app.statedb.persistence.drift.DriftStatus;
import app.statedb.persistence.drift.DriftStatusFinder;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;

/** A preview-only service token kept off production, as a pull-request job uses it. */
@QuarkusTest
class PreviewTokenSmokeIT extends PulumiSmokeBase {

  private static final String DEV = ORG + "/recorder-test/dev";
  private static final String PROD = ORG + "/recorder-test/prod";

  @Inject DriftStatusFinder driftStatusFinder;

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

    // A scheduled drift check: the dry-run refresh is recorded as a check that found no drift.
    execResult(
        preview
            + "env -u PULUMI_SKIP_CONFIRMATIONS pulumi refresh --preview-only --non-interactive"
            + " --stack "
            + DEV);
    StackUpdate check =
        QuarkusTransaction.requiringNew()
            .call(
                () ->
                    StackUpdate.<StackUpdate>find(
                            "kind = ?1 and dryRun = true order by endedAt desc",
                            StackUpdate.Kind.REFRESH)
                        .firstResult());
    assertEquals(StackUpdate.Status.SUCCEEDED, check.status);
    assertEquals(0, check.driftedResources);
    assertEquals(
        DriftStatus.State.IN_SYNC,
        QuarkusTransaction.requiringNew()
            .call(() -> driftStatusFinder.forStack(check.stackId))
            .state());
    Container.ExecResult refresh =
        execAllowingFailure(preview + "pulumi refresh --yes --non-interactive --stack " + DEV);
    assertNotEquals(0, refresh.getExitCode(), refresh::getStdout);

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
