package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import app.statedb.persistence.drift.DriftStatus;
import app.statedb.persistence.drift.DriftStatusFinder;
import app.statedb.persistence.events.UpdateEvent;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.ServiceAccountCreator;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import app.statedb.persistence.tofu.TofuWorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.testsupport.RepoRoot;
import app.statedb.testsupport.TestIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Runs the real CLIs against the {@code cloud} and {@code remote} backends. */
@QuarkusTest
@TestProfile(TerraformCliSmokeIT.Tls.class)
class TerraformCliSmokeIT {

  static final DockerImageName TERRAFORM =
      DockerImageName.parse(
          System.getProperty("terraform.cli.image", "hashicorp/terraform:1.10.5"));
  static final DockerImageName OPENTOFU =
      DockerImageName.parse(
          System.getProperty("opentofu.cli.image", "ghcr.io/opentofu/opentofu:1.9.0"));

  private static final String ORG = "tf-acme";
  private static final String ISS = "local:terraform-cli-smoke";
  private static final String TOKEN = "terraform-cli-smoke-token";
  private static final String HOST = "host.testcontainers.internal";
  private static final Path KEY_DIR = Path.of("target", "terraform-cli-smoke-tls");

  @TestHTTPResource(value = "/", tls = true)
  URL httpsUrl;

  @TestHTTPResource("/")
  URL httpUrl;

  @Inject EntityManager em;

  @Inject ServiceAccountCreator serviceAccounts;

  @Inject DriftStatusFinder driftStatusFinder;

  @Inject TofuWorkspaceLookup lookup;

  @Inject TofuWorkspaceRules rules;

  private static final ObjectMapper JSON = new ObjectMapper();

  private GenericContainer<?> cli;

  @BeforeEach
  void seed() {
    cleanup();
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Organization org = new Organization();
              org.name = ORG;
              org.displayName = ORG;
              org.persistAndFlush();
              User user = new User();
              user.iss = ISS;
              user.sub = ORG;
              user.email = "tf-acme@example.com";
              user.displayName = "Terraform Smoke User";
              user.persistAndFlush();
              OrgMember member = new OrgMember();
              member.orgId = org.id;
              member.userId = user.id;
              member.role = OrgMember.Role.owner;
              member.persistAndFlush();
              ApiToken token = new ApiToken();
              token.tokenHash = TestIdentity.sha256Hex(TOKEN);
              token.userId = user.id;
              token.kind = ApiToken.Kind.oidc;
              token.expiresAt = Instant.now().plusSeconds(3600);
              token.description = "terraform cli smoke fixture";
              token.persistAndFlush();
            });
  }

  @AfterEach
  void stop() {
    if (cli != null) {
      cli.stop();
    }
    cleanup();
  }

  @Test
  void terraform() throws Exception {
    exercise(TERRAFORM, "terraform", "terraform");
  }

  @Test
  void opentofu() throws Exception {
    exercise(OPENTOFU, "tofu", "opentofu");
  }

  @Test
  void terraformDrift() throws Exception {
    driftCheck(TERRAFORM, "terraform");
  }

  @Test
  void opentofuDrift() throws Exception {
    driftCheck(OPENTOFU, "tofu");
  }

  @Test
  void terraformWorkflows() throws Exception {
    workflows(TERRAFORM, "terraform");
  }

  @Test
  void opentofuWorkflows() throws Exception {
    workflows(OPENTOFU, "tofu");
  }

  @Test
  void opentofuEncryptedState() throws Exception {
    startCli(OPENTOFU);
    run("/work/vault", "tofu init -input=false");
    run("/work/vault", "tofu apply -auto-approve -input=false");
    assertEquals("10.9.0.0/16", run("/work/vault", "tofu output -raw cidr").getStdout());
    assertEquals("hunter2", run("/work/vault", "tofu output -raw password").getStdout());

    // The stored state is ciphertext; the console's copy has no sensitive value.
    String state = new String(latest("vault").state, StandardCharsets.UTF_8);
    assertTrue(state.contains("encrypted_data"), state);
    assertFalse(state.contains("10.9.0.0/16"), state);
    String redacted = latest("vault").redactedState.toString();
    assertTrue(redacted.contains("10.9.0.0/16"), redacted);
    assertFalse(redacted.contains("hunter2"), redacted);
    // The CLI marks only the sensitive input; the output it computes from it is unmarked.
    assertFalse(redacted.contains("\"input\":\"attr-secret\""), redacted);
    assertEquals(2, (int) latest("vault").resourceCount);

    // State commands send the full rendering too, so the count follows them.
    TofuStateVersion encrypted = latest("vault");
    String outputsBefore = run("/work/vault", "tofu output -json").getStdout();
    run("/work/vault", "tofu state rm terraform_data.secret");
    assertEquals(1, (int) latest("vault").resourceCount);

    // The API restore refuses encrypted state, so a forced state upload writes the old bytes. The
    // API reads outputs from a rendering, not from ciphertext, so without one it reports none.
    forceWrite("vault", encrypted, false);
    assertTrue(run("/work/vault", "tofu output -raw cidr").getStdout().contains("No outputs"));
    forceWrite("vault", encrypted, true);
    assertTrue(
        run("/work/vault", "tofu state list").getStdout().contains("terraform_data.secret"),
        "the restored state has its resource again");
    assertEquals(outputsBefore, run("/work/vault", "tofu output -json").getStdout());
    assertFalse(latest("vault").redactedState.toString().contains("hunter2"));
    assertNull(latest("vault").resourceCount, "the outputs rendering carries no resource count");
    Container.ExecResult clean =
        attempt("/work/vault", "tofu plan -input=false -detailed-exitcode");
    assertEquals(0, clean.getExitCode(), clean::getStdout);

    // A readable version of a workspace that was encrypted since cannot be restored through the
    // API or the CLI: state push cannot lower the serial, and a failed push keeps the lock.
    String host = HOST + ":" + httpsUrl.getPort();
    run("/work/migrate", "tofu init -input=false");
    run("/work/migrate", "tofu apply -auto-approve -input=false");
    TofuStateVersion readable = latest("migrate");
    useMigrateConfig(host, true, true);
    run("/work/migrate", "tofu apply -auto-approve -input=false");
    TofuStateVersion ciphertext = latest("migrate");
    assertTrue(encrypted(ciphertext), "the apply encrypted the workspace");

    String migrate = workspaceId("migrate");
    assertEquals(200, tfe("POST", "workspaces/" + migrate + "/actions/lock", "").statusCode());
    assertEquals(
        422,
        tfe("PATCH", "workspaces/" + migrate + "/state-versions", rollbackBody(readable))
            .statusCode());
    assertEquals(200, tfe("POST", "workspaces/" + migrate + "/actions/unlock", "").statusCode());
    cli.copyFileToContainer(Transferable.of(readable.state), "/work/migrate/old.tfstate");
    Container.ExecResult push = attempt("/work/migrate", "tofu state push old.tfstate");
    assertTrue(push.getStderr().contains("over newer state"), push::getStderr);
    assertEquals(0, lockCount("migrate"));
    Container.ExecResult forcedPush =
        attempt("/work/migrate", "tofu state push -force old.tfstate");
    assertTrue(forcedPush.getStderr().contains("does not follow"), forcedPush::getStderr);
    assertEquals(ciphertext.id, latest("migrate").id, "the refused pushes left the state alone");
    assertEquals(1, lockCount("migrate"), "the failed push keeps its lock");
    run("/work/migrate", "tofu force-unlock -force " + ORG + "/migrate");

    // A forced upload restores it as plaintext, which a config with an unencrypted fallback reads
    // and the next write encrypts again.
    forceWrite("migrate", readable, true);
    assertEquals(readable.serial, latest("migrate").serial);
    assertFalse(encrypted(latest("migrate")));
    useMigrateConfig(host, true, false);
    assertNotEquals(0, attempt("/work/migrate", "tofu state list").getExitCode());
    useMigrateConfig(host, true, true);
    assertTrue(run("/work/migrate", "tofu state list").getStdout().contains("terraform_data.net"));
    run("/work/migrate", "tofu apply -auto-approve -input=false");
    assertTrue(encrypted(latest("migrate")), "the next apply encrypts the restored state");

    // Ciphertext over readable state needs no fallback.
    forceWrite("migrate", readable, true);
    forceWrite("migrate", ciphertext, true);
    useMigrateConfig(host, true, false);
    assertTrue(run("/work/migrate", "tofu state list").getStdout().contains("terraform_data.net"));
  }

  // Writes a state version's own bytes again, holding the workspace lock as the CLI would.
  private void forceWrite(String workspace, TofuStateVersion version, boolean outputs)
      throws Exception {
    String id = workspaceId(workspace);
    assertEquals(200, tfe("POST", "workspaces/" + id + "/actions/lock", "").statusCode());
    HttpResponse<String> response =
        tfe("POST", "workspaces/" + id + "/state-versions", forcedUpload(version, outputs));
    assertEquals(201, response.statusCode(), response::body);
    assertEquals(200, tfe("POST", "workspaces/" + id + "/actions/unlock", "").statusCode());
  }

  private void useMigrateConfig(String host, boolean encrypted, boolean fallback) {
    cli.copyFileToContainer(
        Transferable.of(migrateConfig(host, encrypted, fallback)), "/work/migrate/main.tf");
  }

  private static String base64(byte[] bytes) {
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static boolean encrypted(TofuStateVersion version) {
    return new String(version.state, StandardCharsets.UTF_8).contains("encrypted_data");
  }

  private String workspaceId(String name) throws Exception {
    return JSON.readTree(tfe("GET", "organizations/" + ORG + "/workspaces/" + name, null).body())
        .path("data")
        .path("id")
        .asText();
  }

  // The create request for writing a state version's own bytes again, whatever its serial. The
  // outputs the API lists for the version go along as the json-state-outputs the CLI sends.
  private String forcedUpload(TofuStateVersion version, boolean withOutputs) throws Exception {
    ObjectNode attributes =
        JSON.createObjectNode()
            .put("serial", version.serial)
            .put("lineage", version.lineage)
            .put("md5", version.md5)
            .put("force", true)
            .put("state", base64(version.state));
    if (withOutputs) {
      ObjectNode outputs = JSON.createObjectNode();
      String path =
          "state-versions/" + TofuIds.stateVersion(version.id) + "/outputs?page%5Bsize%5D=100";
      for (JsonNode output : JSON.readTree(tfe("GET", path, null).body()).path("data")) {
        JsonNode listed = output.path("attributes");
        ObjectNode entry = outputs.putObject(listed.path("name").asText());
        entry.put("sensitive", listed.path("sensitive").asBoolean());
        if (!listed.path("sensitive").asBoolean()) {
          entry.set("value", listed.path("value"));
        }
      }
      attributes.put(
          "json-state-outputs", base64(outputs.toString().getBytes(StandardCharsets.UTF_8)));
    }
    ObjectNode data = JSON.createObjectNode().put("type", "state-versions");
    data.set("attributes", attributes);
    return JSON.createObjectNode().set("data", data).toString();
  }

  // The same workspace before and after its state is encrypted, optionally reading plaintext too.
  private static String migrateConfig(String host, boolean encrypted, boolean fallback) {
    String encryption =
        !encrypted
            ? ""
            : """
              encryption {
                key_provider "pbkdf2" "main" {
                  passphrase = "terraform-cli-smoke-passphrase"
                }
                method "aes_gcm" "main" {
                  keys = key_provider.pbkdf2.main
                }
                method "unencrypted" "migrate" {}
                state {
                  method = method.aes_gcm.main
                  %s
                }
              }
              """
                .formatted(
                    fallback ? "fallback {\n      method = method.unencrypted.migrate\n    }" : "");
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "migrate"
        }
      }
    %s}

    resource "terraform_data" "net" {
      input = "%s"
    }
    """
        .formatted(host, ORG, encryption, encrypted ? "after" : "before");
  }

  // A restored version is the state the next plan reads, and the CLI applies on top of it.
  @Test
  void terraformRestore() throws Exception {
    startCli(TERRAFORM);
    run("/work/restore", "terraform init -input=false");
    run("/work/restore", "terraform apply -auto-approve -input=false");
    cli.copyFileToContainer(
        Transferable.of(restoreConfig(HOST + ":" + httpsUrl.getPort(), true)),
        "/work/restore/main.tf");
    run("/work/restore", "terraform apply -auto-approve -input=false");
    Container.ExecResult clean =
        attempt("/work/restore", "terraform plan -input=false -detailed-exitcode");
    assertEquals(0, clean.getExitCode(), clean::getStdout);

    String filters =
        "filter%5Borganization%5D%5Bname%5D=" + ORG + "&filter%5Bworkspace%5D%5Bname%5D=restore";
    JsonNode versions =
        JSON.readTree(tfe("GET", "state-versions?" + filters, null).body()).path("data");
    assertEquals(2, versions.size(), versions::toString);
    String workspace =
        JSON.readTree(tfe("GET", "organizations/" + ORG + "/workspaces/restore", null).body())
            .path("data")
            .path("id")
            .asText();
    assertEquals(200, tfe("POST", "workspaces/" + workspace + "/actions/lock", "").statusCode());
    String rollback = rollbackBody(versions.path(1).path("id").asText());
    HttpResponse<String> restored =
        tfe("PATCH", "workspaces/" + workspace + "/state-versions", rollback);
    assertEquals(201, restored.statusCode(), restored::body);
    assertEquals(200, tfe("POST", "workspaces/" + workspace + "/actions/unlock", "").statusCode());
    assertEquals(3, stateVersions("restore"));

    // The restored state lacks the second resource, so the plan creates it again.
    Container.ExecResult plan =
        attempt("/work/restore", "terraform plan -input=false -detailed-exitcode");
    assertEquals(2, plan.getExitCode(), plan::getStdout);
    assertTrue(plan.getStdout().contains("1 to add, 0 to change, 0 to destroy"), plan::getStdout);
    run("/work/restore", "terraform apply -auto-approve -input=false");
    assertEquals(4, stateVersions("restore"));
    assertEquals("second", run("/work/restore", "terraform output -raw second").getStdout());
  }

  // The tfe provider manages a project and a workspace and reads another workspace's outputs.
  @Test
  void terraformTfeProvider() throws Exception {
    startCli(TERRAFORM);
    run("/work/cloud", "terraform init -input=false");
    run("/work/cloud", "terraform apply -auto-approve -input=false");

    // The provider comes from the public registry, which the test CA alone cannot verify.
    Container.ExecResult tools =
        cli.execInContainer(
            "sh",
            "-c",
            "env -u SSL_CERT_FILE apk add --no-cache ca-certificates"
                + " && cat /etc/ssl/certs/ca-certificates.crt /certs/ca.pem > /certs/all.pem");
    assertEquals(0, tools.getExitCode(), tools::getStderr);
    String terraform = "SSL_CERT_FILE=/certs/all.pem terraform";
    run("/work/tfe", terraform + " init -input=false");
    run("/work/tfe", terraform + " apply -auto-approve -input=false");
    assertEquals("10.0.0.0/16", run("/work/tfe", "terraform output -raw cidr").getStdout());
    assertEquals("hunter2", run("/work/tfe", "terraform output -raw password").getStdout());
    assertEquals("apps", projectOf("consumer"));
    String ids = run("/work/tfe", "terraform output -json ids").getStdout();
    assertTrue(ids.contains("\"network\"") && ids.contains("\"consumer\""), ids);
    assertTrue(
        run("/work/tfe", "terraform output -raw default_project").getStdout().startsWith("prj-"));

    // The workspace reads back the settings the provider sent, so nothing drifts.
    Container.ExecResult clean =
        attempt("/work/tfe", terraform + " plan -input=false -detailed-exitcode");
    assertEquals(0, clean.getExitCode(), clean::getStdout);

    run("/work/tfe", terraform + " destroy -auto-approve -input=false");
    assertEquals(List.of("network"), workspaceNames());
  }

  private HttpResponse<String> tfe(String method, String path, String body) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(httpUrl.toURI().resolve("/tfe/api/v2/" + path))
                .header("Authorization", "Bearer " + TOKEN)
                .header("Content-Type", "application/vnd.api+json")
                .method(
                    method,
                    body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String rollbackBody(TofuStateVersion version) {
    return rollbackBody(TofuIds.stateVersion(version.id));
  }

  private static String rollbackBody(String stateVersion) {
    return """
    {"data": {"type": "state-versions", "relationships": {"rollback-state-version":
      {"data": {"type": "state-versions", "id": "%s"}}}}}
    """
        .formatted(stateVersion);
  }

  private static String restoreConfig(String host, boolean second) {
    String extra =
        second
            ? """
            resource "terraform_data" "second" {
              input = "second"
            }

            output "second" {
              value = terraform_data.second.output
            }
            """
            : "";
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "restore"
        }
      }
    }

    resource "terraform_data" "first" {
      input = "first"
    }

    %s"""
        .formatted(host, ORG, extra);
  }

  private void exercise(DockerImageName image, String bin, String runtime) throws Exception {
    startCli(image);

    // init creates the workspace; apply stores state; output reads it back.
    run("/work/cloud", bin + " init -input=false");
    run("/work/cloud", bin + " apply -auto-approve -input=false");
    assertEquals("10.0.0.0/16", run("/work/cloud", bin + " output -raw cidr").getStdout());
    assertEquals("hunter2", run("/work/cloud", bin + " output -raw password").getStdout());

    // login checks a pasted token and stores it where only the default CLI config reads it.
    String host = HOST + ":" + httpsUrl.getPort();
    String defaults = "env -u TF_CLI_CONFIG_FILE ";
    String login =
        run(
                "/work/cloud",
                // Terraform writes the token file but does not create its directory.
                "mkdir -p ~/.terraform.d && (echo yes; sleep 2; echo "
                    + TOKEN
                    + ") | "
                    + defaults
                    + bin
                    + " login "
                    + host)
            .getStdout();
    assertTrue(login.contains("Retrieved token for user Terraform Smoke User"), login);
    assertEquals(
        "10.0.0.0/16", run("/work/cloud", defaults + bin + " output -raw cidr").getStdout());
    run("/work/cloud", defaults + bin + " logout " + host);

    // CI uploads a saved plan; only masked values are stored from it.
    run("/work/cloud", bin + " plan -input=false -replace=terraform_data.net -out=/tmp/tfplan");
    String plan = run("/work/cloud", bin + " show -json /tmp/tfplan").getStdout();
    HttpResponse<String> uploaded =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(
                        httpUrl
                            .toURI()
                            .resolve(
                                "/tfe/api/v2/organizations/"
                                    + ORG
                                    + "/workspaces/network/plans?cli="
                                    + runtime))
                    .header("Authorization", "Bearer " + TOKEN)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(plan))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    assertEquals(201, uploaded.statusCode(), uploaded::body);
    String events =
        QuarkusTransaction.requiringNew()
            .call(
                () ->
                    StackUpdate.<StackUpdate>list(
                            "dryRun = true and runtime like ?1", runtime + " %")
                        .stream()
                        .flatMap(
                            update -> UpdateEvent.<UpdateEvent>list("updateId", update.id).stream())
                        .map(event -> event.payload.toString())
                        .collect(Collectors.joining(",")));
    assertTrue(events.contains("\"op\":\"replace\""), events);
    assertTrue(events.contains("terraform_data.net"), events);
    assertFalse(events.contains("hunter2"), events);

    // The reviewed plan applies as saved; once state moves on, the CLI rejects it as stale.
    run("/work/cloud", "cp /tmp/tfplan /tmp/tfplan-again");
    run("/work/cloud", bin + " apply -input=false /tmp/tfplan");
    Container.ExecResult stale =
        attempt("/work/cloud", bin + " apply -input=false /tmp/tfplan-again");
    assertNotEquals(0, stale.getExitCode());
    assertTrue(
        (stale.getStdout() + stale.getStderr()).contains("stale"),
        () -> stale.getStdout() + stale.getStderr());

    // The Action's script: a plan reviewed on pull request #7 applies on merge unless it differs.
    String planToken = serviceAccount("pr-plan", AccessProfile.preview, Mode.except, "*-prod");
    String applyToken = serviceAccount("deploy", AccessProfile.deploy, Mode.only, "network");
    installAction("bash curl git jq");
    // Without the fixture's CLI config, the script hands the CLI its own token.
    String action =
        " INPUT_HOSTNAME="
            + host
            + " INPUT_ORGANIZATION="
            + ORG
            + " INPUT_WORKSPACE=network INPUT_CLI="
            + bin
            + " INPUT_COMMENT=false INPUT_PULL_REQUEST=7"
            + " INPUT_PLAN_ARGS=-replace=terraform_data.net GITHUB_REPOSITORY=acme/infra"
            + " GITHUB_EVENT_NAME=push GITHUB_EVENT_PATH=/dev/null"
            + " GITHUB_OUTPUT=/tmp/action-output GITHUB_WORKSPACE=/work"
            + " env -u TF_CLI_CONFIG_FILE bash /action/statedb-terraform.sh";
    String planJob = " INPUT_TOKEN=" + planToken + action;
    String applyJob = " INPUT_TOKEN=" + applyToken + action;
    // The read-only token cannot take the lock, so the plan step must skip it.
    Container.ExecResult locked =
        attempt("/work/cloud", "INPUT_MODE=plan GITHUB_SHA=" + "a".repeat(40) + planJob);
    assertNotEquals(0, locked.getExitCode(), locked::getStdout);
    run("/work/cloud", "INPUT_MODE=plan INPUT_LOCK=false GITHUB_SHA=" + "a".repeat(40) + planJob);
    // A pull request must not be able to move the workspace in the console's tree.
    assertNull(tag("network", "vcs:repo"));
    // Nor can it verify a merge plan or apply.
    Container.ExecResult readOnlyApply =
        attempt("/work/cloud", "INPUT_MODE=apply GITHUB_SHA=" + "b".repeat(40) + planJob);
    assertNotEquals(0, readOnlyApply.getExitCode(), readOnlyApply::getStdout);
    assertEquals(0, lockCount("network"));
    run("/work/cloud", "INPUT_MODE=apply GITHUB_SHA=" + "b".repeat(40) + applyJob);
    assertEquals("true", latestApplyPlan("network", "matches"));
    assertEquals("7", latestApplyEnvironment("network", "ci.pr.number"));
    assertEquals("github.com", tag("network", "vcs:kind"));
    assertEquals("acme", tag("network", "vcs:owner"));
    assertEquals("infra", tag("network", "vcs:repo"));
    assertEquals("cloud", tag("network", "vcs:root"));
    // The reviewed plan was applied, so a later merge job has nothing to apply.
    long applied = stateVersions("network");
    String merge = applyJob.replace("INPUT_PLAN_ARGS=-replace=terraform_data.net ", "");
    String skipped =
        run("/work/cloud", "INPUT_MODE=apply GITHUB_SHA=" + "c".repeat(40) + merge).getStdout();
    assertTrue(
        skipped.contains("the plan reviewed on pull request #7 was already applied"), skipped);
    assertEquals(applied, stateVersions("network"));

    long before = stateVersions("network");
    assertTrue(before > 0);
    run("/work/cloud", bin + " apply -auto-approve -input=false -replace=terraform_data.net");
    assertTrue(stateVersions("network") > before);
    assertEquals(runtime, latestRuntime("network").split(" ")[0]);

    // A killed apply leaves the workspace locked until force-unlock releases it.
    cli.execInContainer(
        "sh",
        "-c",
        "cd /work/cloud && SLEEP=600 nohup "
            + bin
            + " apply -auto-approve -input=false -replace=terraform_data.slow"
            + " > /tmp/held.log 2>&1 &");
    awaitLocked("network");
    Container.ExecResult blocked =
        attempt("/work/cloud", bin + " plan -input=false -lock-timeout=0");
    assertNotEquals(0, blocked.getExitCode());
    assertTrue(
        (blocked.getStdout() + blocked.getStderr()).contains("lock"),
        () -> "expected a lock error:\n" + blocked.getStdout() + blocked.getStderr());
    cli.execInContainer("sh", "-c", "pkill -9 " + bin + " ; pkill -9 sleep ; true");
    run("/work/cloud", bin + " force-unlock -force " + ORG + "/network");
    run("/work/cloud", bin + " apply -auto-approve -input=false");

    // The cloud block's project places a new workspace in that Terraform project, creating it.
    run("/work/edge", bin + " init -input=false");
    run("/work/edge", bin + " apply -auto-approve -input=false");
    assertEquals("platform", projectOf("edge"));
    assertEquals("default", projectOf("network"));

    // The remote backend's prefix maps CLI workspaces onto state-db workspaces.
    Container.ExecResult empty = attempt("/work/remote", bin + " init -input=false");
    assertTrue(empty.getStderr().contains("No existing workspaces"), empty::getStderr);
    run("/work/remote", bin + " workspace new dev");
    run("/work/remote", bin + " init -input=false");
    run("/work/remote", bin + " apply -auto-approve -input=false");
    run("/work/remote", bin + " workspace new staging");
    String listed = run("/work/remote", bin + " workspace list").getStdout();
    assertTrue(listed.contains("dev") && listed.contains("staging"), listed);
    run("/work/remote", bin + " workspace select dev");
    run("/work/remote", bin + " workspace delete staging");
    assertEquals(List.of("app-dev", "edge", "network"), workspaceNames());
  }

  /** The Action's workflows beyond merge: promotion, applying before merge, and PR sandboxes. */
  private void workflows(DockerImageName image, String bin) throws Exception {
    try (GitHubStub github = GitHubStub.start()) {
      Testcontainers.exposeHostPorts(github.port());
      startCli(image);
      installAction("bash curl git jq");
      run("/work/flow", bin + " init -input=false");

      String planToken = serviceAccount("flow-plan", AccessProfile.preview, Mode.except, "*-prod");
      String deployToken = serviceAccount("flow-deploy", AccessProfile.deploy, Mode.only, "flow");
      String sandboxToken =
          serviceAccount("sandboxes", AccessProfile.stack_lifecycle, Mode.only, "pr-*");
      String base =
          " INPUT_HOSTNAME="
              + HOST
              + ":"
              + httpsUrl.getPort()
              + " INPUT_ORGANIZATION="
              + ORG
              + " INPUT_CLI="
              + bin
              + " INPUT_GITHUB_TOKEN=stub GITHUB_REPOSITORY=acme/infra GITHUB_API_URL=http://"
              + HOST
              + ":"
              + github.port()
              + " GITHUB_SERVER_URL=https://github.com GITHUB_RUN_ID=77 GITHUB_RUN_ATTEMPT=2"
              + " GITHUB_WORKFLOW=deploy GITHUB_JOB=terraform GITHUB_WORKSPACE=/work"
              + " GITHUB_OUTPUT=/tmp/action-output";
      String script = " env -u TF_CLI_CONFIG_FILE bash /action/statedb-terraform.sh";

      promotionAndEmptyPlans(bin, base, script, planToken, deployToken);

      // Apply before merge: only the plan reviewed for the pull request's current head applies.
      run(
          "/work/flow",
          "git init -q && git config user.name ci && git config user.email ci@example.com");
      String first = commit("one");
      String second = commit("two");
      run(
          "/work/flow",
          "git branch pr && git checkout -q --orphan base && git commit -q --allow-empty"
              + " -m base && git checkout -q -b merge && git merge -q --allow-unrelated-histories"
              + " --no-ff -m merge pr && git checkout -q "
              + second);
      String pr = base + " INPUT_WORKSPACE=flow INPUT_PLAN_ARGS=-var=size=5";
      String review =
          " INPUT_MODE=plan INPUT_LOCK=false GITHUB_EVENT_NAME=pull_request GITHUB_SHA="
              + "d".repeat(40)
              + " INPUT_TOKEN="
              + planToken
              + pr;
      String approve =
          "INPUT_MODE=apply INPUT_PULL_REQUEST=31 GITHUB_EVENT_NAME=workflow_dispatch"
              + " GITHUB_EVENT_PATH=/dev/null GITHUB_SHA="
              + "1".repeat(40)
              + " INPUT_TOKEN="
              + deployToken
              + pr;
      // A fork's pull request is never planned with the workflow's token.
      Container.ExecResult forkPlan =
          attempt(
              "/work/flow",
              "GITHUB_EVENT_PATH="
                  + event(33, first, "someone/infra")
                  + review.replace("=pull_request ", "=pull_request_target ")
                  + script);
      assertNotEquals(0, forkPlan.getExitCode());
      assertTrue(forkPlan.getStderr().contains("from a fork"), forkPlan::getStderr);
      Container.ExecResult forkDrift =
          attempt(
              "/work/flow",
              "GITHUB_EVENT_PATH="
                  + event(33, first, "someone/infra")
                  + review
                      .replace("INPUT_MODE=plan", "INPUT_MODE=drift")
                      .replace("=pull_request ", "=pull_request_target ")
                  + script);
      assertNotEquals(0, forkDrift.getExitCode());
      assertTrue(forkDrift.getStderr().contains("from a fork"), forkDrift::getStderr);
      // The pull-request input cannot point a fork's event at another pull request.
      Container.ExecResult otherPull =
          attempt(
              "/work/flow",
              "INPUT_PULL_REQUEST=31 GITHUB_EVENT_PATH="
                  + event(33, first, "someone/infra")
                  + review.replace("=pull_request ", "=pull_request_target ")
                  + script);
      assertNotEquals(0, otherPull.getExitCode());
      assertTrue(
          otherPull.getStderr().contains("is not the event's pull request #33"),
          otherPull::getStderr);
      github.pullRequest(31, first, "acme/infra");
      // The report is found past the first page of comments.
      github.otherComments(31, 100);
      run("/work/flow", "GITHUB_EVENT_PATH=" + event(31, first, "acme/infra") + review + script);
      assertTrue(github.comment(31).startsWith("<!-- statedb-plan:" + ORG + "/flow -->"));
      github.pullRequest(31, second, "acme/infra");
      Container.ExecResult moved = attempt("/work/flow", approve + script);
      assertNotEquals(0, moved.getExitCode());
      assertTrue(
          moved.getStderr().contains("the head moved after the last review"), moved::getStderr);
      // A plan from a comment records the pull request's head, not the default branch's commit.
      run(
          "/work/flow",
          "INPUT_PULL_REQUEST=31 GITHUB_EVENT_PATH=/dev/null"
              + review.replace("=pull_request ", "=issue_comment ")
              + script);
      // A push while the job plans is found before the apply.
      long beforePush = stateVersions("flow");
      // A push after the pull_request event leaves the job's checkout behind the pull request.
      Container.ExecResult behind =
          attempt(
              "/work/flow",
              "GITHUB_EVENT_PATH="
                  + event(31, first, "acme/infra")
                  + " "
                  + approve
                      .replace("workflow_dispatch", "pull_request")
                      .replace(" GITHUB_EVENT_PATH=/dev/null", "")
                  + script);
      assertNotEquals(0, behind.getExitCode());
      assertTrue(
          behind.getStderr().contains("moved to " + second.substring(0, 7)), behind::getStderr);
      // A dispatch apply reads the checked-out commit, so an older checkout is behind as well.
      run("/work/flow", "git checkout -q " + first);
      Container.ExecResult olderCheckout = attempt("/work/flow", approve + script);
      assertNotEquals(0, olderCheckout.getExitCode());
      assertTrue(
          olderCheckout.getStderr().contains("moved to " + second.substring(0, 7)),
          olderCheckout::getStderr);
      // A checkout that is already behind is refused before the job plans.
      assertFalse(
          (olderCheckout.getStdout() + olderCheckout.getStderr())
              .contains("successfully initialized"),
          olderCheckout::getStdout);
      run("/work/flow", "git checkout -q " + second);
      assertEquals(beforePush, stateVersions("flow"));
      // Without a git checkout there is no commit to bind the apply to.
      Container.ExecResult noGit = attempt("/tmp", approve + script);
      assertNotEquals(0, noGit.getExitCode());
      assertTrue(noGit.getStderr().contains("needs a git checkout"), noGit::getStderr);
      assertEquals(beforePush, stateVersions("flow"));
      // The dispatch job reads the PR before planning, and again after planning and verifying.
      github.moveHeadAfter(31, 1, "0".repeat(40));
      Container.ExecResult early = attempt("/work/flow", approve + script);
      assertNotEquals(0, early.getExitCode());
      assertTrue(early.getStderr().contains("moved to 0000000"), early::getStderr);
      assertEquals(beforePush, stateVersions("flow"));
      github.pullRequest(31, second, "acme/infra");
      github.moveHeadAfter(31, 2, "0".repeat(40));
      Container.ExecResult pushed = attempt("/work/flow", approve + script);
      assertNotEquals(0, pushed.getExitCode());
      assertTrue(
          pushed.getStderr().contains("moved to 0000000 after the job's checkout"),
          pushed::getStderr);
      assertEquals(beforePush, stateVersions("flow"));
      // A push after the plan was verified is found before the apply.
      github.pullRequest(31, second, "acme/infra");
      github.moveHeadAfter(31, 3, "0".repeat(40));
      Container.ExecResult afterVerify = attempt("/work/flow", approve + script);
      assertNotEquals(0, afterVerify.getExitCode());
      assertTrue(
          afterVerify.getStderr().contains("moved to 0000000 after the job's checkout"),
          afterVerify::getStderr);
      assertEquals(beforePush, stateVersions("flow"));
      // A merge while another run plans stops that run before it claims the reviewed plan.
      github.pullRequest(31, second, "acme/infra");
      github.mergeAfter(31, 2);
      Container.ExecResult mergedMeanwhile =
          attempt("/work/flow", approve + " GITHUB_RUN_ID=79" + script);
      assertNotEquals(0, mergedMeanwhile.getExitCode());
      assertTrue(
          mergedMeanwhile.getStderr().contains("closed while the job planned"),
          mergedMeanwhile::getStderr);
      assertEquals(beforePush, stateVersions("flow"));
      github.pullRequest(31, second, "acme/infra");
      // The merge ref of the pull request is the head it merges.
      run("/work/flow", "git checkout -q merge");
      run("/work/flow", approve + script);
      assertEquals("31", latestApplyEnvironment("flow", "ci.pr.number"));
      assertEquals(second, latestApplyEnvironment("flow", "git.head"));
      String applied = github.comment(31);
      // The note names the commit it applied, which a newer head's report may sit above.
      String appliedNote = "**Applied** `" + second.substring(0, 7) + "` as ";
      assertTrue(applied.contains(appliedNote + "[state v"), applied);
      assertTrue(
          applied.contains("[CI run](https://github.com/acme/infra/actions/runs/77"), applied);
      assertEquals("github.com", tag("flow", "vcs:kind"));

      // The merge finds the plan applied before merge and says where it went, then succeeds.
      String merge =
          "INPUT_MODE=apply INPUT_PULL_REQUEST=31 GITHUB_EVENT_NAME=push"
              + " GITHUB_EVENT_PATH=/dev/null GITHUB_STEP_SUMMARY=/tmp/merge-summary GITHUB_SHA="
              + "2".repeat(40)
              + " INPUT_TOKEN="
              + deployToken
              + pr
              + " GITHUB_RUN_ID=78";
      long versions = stateVersions("flow");
      // A merge that plans more than the pull request applied is refused rather than skipped.
      Container.ExecResult further =
          attempt("/work/flow", merge.replace("size=5", "size=6") + script);
      assertNotEquals(0, further.getExitCode());
      assertTrue(
          further.getStderr().contains("but this commit plans further changes"),
          further::getStderr);
      assertEquals(versions, stateVersions("flow"));
      run("/work/flow", merge + script);
      assertEquals(versions, stateVersions("flow"));
      // The note links the earlier apply's state version and run, not the merge's run.
      String appliedAs = applied.substring(applied.lastIndexOf(appliedNote) + appliedNote.length());
      assertTrue(appliedAs.contains("/runs/77/attempts/2)"), appliedAs);
      String note = "Already applied before merge as " + appliedAs.strip();
      String merged = github.comment(31);
      assertTrue(merged.endsWith("\n\n" + note), merged);
      String summary = run("/work/flow", "cat /tmp/merge-summary").getStdout();
      assertEquals(note, summary.strip());
      long comments = github.commentCount(31);
      run("/work/flow", merge + script);
      assertEquals(merged, github.comment(31));
      assertEquals(comments, github.commentCount(31));
      // Only the push of its merge commit applies a merged pull request.
      github.pullRequest(34, second, "acme/infra");
      github.merge(34);
      Container.ExecResult afterMerge =
          attempt("/work/flow", approve.replace("=31 ", "=34 ") + script);
      assertNotEquals(0, afterMerge.getExitCode());
      assertTrue(
          afterMerge.getStderr().contains("pull request #34 is merged"), afterMerge::getStderr);
      github.pullRequest(32, second, "someone/infra");
      Container.ExecResult fork = attempt("/work/flow", approve.replace("=31 ", "=32 ") + script);
      assertNotEquals(0, fork.getExitCode());
      assertTrue(fork.getStderr().contains("from a fork"), fork::getStderr);

      sandboxes(github, bin, base, script, sandboxToken);
    }
  }

  // Promotion by plan id, an empty configuration, marks that change, and plans without changes.
  private void promotionAndEmptyPlans(
      String bin, String base, String script, String planToken, String deployToken)
      throws Exception {
    String dispatch =
        base
            + " INPUT_WORKSPACE=flow INPUT_COMMENT=false GITHUB_EVENT_NAME=workflow_dispatch"
            + " GITHUB_EVENT_PATH=/dev/null GITHUB_SHA="
            + "1".repeat(40);
    // Promotion: a plan recorded without a pull request applies by its id, once.
    String planJob = "INPUT_MODE=plan INPUT_LOCK=false INPUT_TOKEN=" + planToken + dispatch;
    String reviewed = planId("INPUT_PLAN_ARGS=-var=size=2 " + planJob + script);
    String promote =
        " INPUT_MODE=apply INPUT_PLAN_ARGS=-var=size=2 INPUT_TOKEN=" + deployToken + dispatch;
    run("/work/flow", "INPUT_PLAN_ID=" + reviewed + promote + script);
    assertEquals("true", latestApplyPlan("flow", "matches"));
    assertEquals(
        "https://github.com/acme/infra/actions/runs/77/attempts/2",
        latestApplyEnvironment("flow", "ci.build.url"));
    assertEquals("deploy", latestApplyEnvironment("flow", "ci.workflow"));
    Container.ExecResult again =
        attempt("/work/flow", "INPUT_PLAN_ID=" + reviewed + promote + script);
    assertNotEquals(0, again.getExitCode());
    assertTrue(
        again.getStderr().contains("plan " + reviewed + " was already applied"), again::getStderr);
    String other = planId("INPUT_PLAN_ARGS=-var=size=3 " + planJob + script);
    Container.ExecResult differs =
        attempt(
            "/work/flow", "INPUT_PLAN_ID=" + other + promote.replace("size=2", "size=4") + script);
    assertNotEquals(0, differs.getExitCode());
    assertTrue(
        differs.getStderr().contains("the plan differs from plan " + other), differs::getStderr);

    // A plan that replaces a resource shows as a replace in the run of its state, and a second
    // promotion returns the configuration to its first generation.
    for (String generation : new String[] {"2", "1"}) {
      String args = "INPUT_PLAN_ARGS='-var=size=2 -var=generation=" + generation + "' ";
      String replacePlan = planId(args + planJob + script);
      run(
          "/work/flow",
          "INPUT_PLAN_ID="
              + replacePlan
              + " "
              + args
              + promote.replace(" INPUT_PLAN_ARGS=-var=size=2", "")
              + script);
      RunChanges.ResourceChange replaced = latestApplyChange("flow", "terraform_data.app");
      assertEquals("replace", replaced.op(), replaced::toString);
      assertEquals(List.of("triggers_replace"), replaced.replaceReasons());
    }

    // A configuration with nothing in it plans and promotes like any other.
    run("/work/empty", bin + " init -input=false");
    String emptyDeployToken =
        serviceAccount("empty-deploy", AccessProfile.deploy, Mode.only, "empty");
    String emptyJob = dispatch.replace("INPUT_WORKSPACE=flow", "INPUT_WORKSPACE=empty");
    String emptyPlan =
        planId(
            "cd /work/empty && INPUT_MODE=plan INPUT_LOCK=false INPUT_TOKEN="
                + planToken
                + emptyJob
                + script);
    run(
        "/work/empty",
        "INPUT_PLAN_ID="
            + emptyPlan
            + " INPUT_MODE=apply INPUT_TOKEN="
            + emptyDeployToken
            + emptyJob
            + script);

    // An attribute that goes from wholly to partly sensitive shows no secret on either side.
    run("/work/marks", bin + " init -input=false");
    run(
        "/work/marks",
        bin
            + " apply -auto-approve -input=false -var=whole=true -var=secret=old-secret-9"
            + " -var=region=us");
    String marksPlan =
        planId(
            "cd /work/marks && INPUT_MODE=plan INPUT_LOCK=false INPUT_TOKEN="
                + planToken
                + dispatch.replace("INPUT_WORKSPACE=flow", "INPUT_WORKSPACE=marks")
                + " INPUT_PLAN_ARGS='-var=whole=false -var=secret=new-secret-9 -var=region=eu'"
                + script);
    String marked = planEvents(marksPlan);
    assertTrue(marked.contains("terraform_data.cfg"), marked);
    assertFalse(marked.contains("old-secret-9"), marked);
    assertFalse(marked.contains("new-secret-9"), marked);

    // A workspace whose state already matches its configuration plans with no changes.
    planId("INPUT_PLAN_ARGS=-var=size=2 " + planJob + script);

    // A plan that only invokes actions has no changes to review, though it is not empty.
    cli.copyFileToContainer(Transferable.of(INVOKE_ONLY_CLI, 0755), "/shim/" + bin);
    Container.ExecResult invoked =
        attempt(
            "/work/flow",
            "PATH=/shim:$PATH INPUT_MODE=plan INPUT_LOCK=false INPUT_TOKEN="
                + planToken
                + dispatch
                + script);
    assertNotEquals(0, invoked.getExitCode());
    assertTrue(invoked.getStderr().contains("only invokes actions"), invoked::getStderr);
  }

  // Sandboxes: the CLI does not create a workspace that only TF_WORKSPACE names.
  private void sandboxes(
      GitHubStub github, String bin, String base, String script, String sandboxToken)
      throws Exception {
    Container.ExecResult missing =
        attempt("/work/sandbox", "TF_WORKSPACE=pr-acme_infra-21 " + bin + " init -input=false");
    assertNotEquals(0, missing.getExitCode());
    assertTrue(
        (missing.getStdout() + missing.getStderr()).contains("failed to find workspace"),
        missing::getStderr);
    assertFalse(workspaceNames().contains("pr-acme_infra-21"));
    // The default sandbox name holds the repository: pr-acme_infra-21.
    github.pullRequest(21, "9".repeat(40), "acme/infra");
    String opened = event(21, "9".repeat(40), "acme/infra");
    String sandbox =
        base
            + " INPUT_SANDBOX=true INPUT_PROJECT=sandboxes INPUT_COMMENT=false"
            + " GITHUB_EVENT_NAME=pull_request GITHUB_EVENT_PATH="
            + opened
            + " INPUT_TOKEN="
            + sandboxToken;
    run("/work/sandbox", "INPUT_MODE=apply INPUT_PLAN_ARGS=-var=size=1" + sandbox + script);
    assertEquals("sandboxes", projectOf("pr-acme_infra-21"));
    assertEquals(1, stateVersions("pr-acme_infra-21"));
    assertEquals("21", latestApplyEnvironment("pr-acme_infra-21", "ci.pr.number"));
    run("/work/sandbox", "INPUT_MODE=apply INPUT_PLAN_ARGS=-var=size=2" + sandbox + script);
    assertEquals(2, stateVersions("pr-acme_infra-21"));
    assertEquals(409, safeDelete("pr-acme_infra-21", sandboxToken));
    // A name the template does not give this pull request is never touched.
    String close = "INPUT_MODE=destroy-sandbox";
    Container.ExecResult outside =
        attempt("/work/sandbox", close + " INPUT_WORKSPACE=flow" + sandbox + script);
    assertNotEquals(0, outside.getExitCode());
    assertTrue(
        outside.getStderr().contains("is not the sandbox pr-acme_infra-21"), outside::getStderr);
    String fromFork = event(21, "9".repeat(40), "someone/infra");
    Container.ExecResult forked =
        attempt("/work/sandbox", close + sandbox.replace(opened, fromFork) + script);
    assertNotEquals(0, forked.getExitCode());
    assertTrue(forked.getStderr().contains("from a fork"), forked::getStderr);
    assertTrue(workspaceNames().containsAll(List.of("flow", "pr-acme_infra-21")));
    // A cleanup that runs after the pull request was reopened leaves the sandbox.
    String reopened = run("/work/sandbox", close + sandbox + script).getStdout();
    assertTrue(reopened.contains("pull request #21 is open"), reopened);
    assertTrue(workspaceNames().contains("pr-acme_infra-21"));
    github.close(21);
    run("/work/sandbox", close + sandbox + script);
    assertFalse(workspaceNames().contains("pr-acme_infra-21"));
    // A rerun of the apply after the pull request closed does not recreate the sandbox.
    Container.ExecResult rerun =
        attempt("/work/sandbox", "INPUT_MODE=apply INPUT_PLAN_ARGS=-var=size=2" + sandbox + script);
    assertNotEquals(0, rerun.getExitCode());
    assertTrue(rerun.getStderr().contains("pull request #21 is closed"), rerun::getStderr);
    assertFalse(workspaceNames().contains("pr-acme_infra-21"));
    assertTrue(workspaceNames().contains("flow"));
  }

  // The package index is verified with the system CAs, not the test CA the CLIs trust.
  private void installAction(String packages) throws Exception {
    Container.ExecResult tools =
        cli.execInContainer("sh", "-c", "env -u SSL_CERT_FILE apk add --no-cache " + packages);
    assertEquals(0, tools.getExitCode(), tools::getStderr);
    cli.copyFileToContainer(
        MountableFile.forHostPath(
            RepoRoot.get().resolve("actions/terraform/statedb-terraform.sh"), 0755),
        "/action/statedb-terraform.sh");
  }

  // Commits an empty change in /work/flow and returns its sha.
  private String commit(String message) throws Exception {
    return run("/work/flow", "git commit -q --allow-empty -m " + message + " && git rev-parse HEAD")
        .getStdout()
        .strip();
  }

  // Runs a plan job and returns the plan id it outputs.
  private String planId(String job) throws Exception {
    run("/work/flow", "rm -f /tmp/action-output && " + job);
    String out = run("/work/flow", "cat /tmp/action-output").getStdout();
    return out.lines()
        .filter(line -> line.startsWith("plan-id="))
        .map(line -> line.substring("plan-id=".length()))
        .findFirst()
        .orElseThrow();
  }

  // Writes a pull_request event for the Action to read and returns its path in the container.
  private String event(int number, String head, String headRepository) {
    String path = "/tmp/event-" + number + "-" + head + "-" + headRepository.replace('/', '-');
    cli.copyFileToContainer(
        Transferable.of(
            """
            {"pull_request": {"number": %d, "head": {"sha": "%s", "repo": {"full_name": "%s"}},
              "base": {"repo": {"full_name": "acme/infra"}}}}
            """
                .formatted(number, head, headRepository)),
        path);
    return path;
  }

  private int safeDelete(String workspace, String token) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(
                    httpUrl
                        .toURI()
                        .resolve(
                            "/tfe/api/v2/organizations/"
                                + ORG
                                + "/workspaces/"
                                + workspace
                                + "/actions/safe-delete"))
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.discarding())
        .statusCode();
  }

  // The Action's drift mode with a preview-only token: clean until the file changes out of band.
  private void driftCheck(DockerImageName image, String bin) throws Exception {
    startCli(image);
    installAction("bash curl jq ca-certificates");
    // The provider comes from the public registry, which the test CA alone cannot verify.
    run("/work/drift", "cat /etc/ssl/certs/ca-certificates.crt /certs/ca.pem > /certs/all.pem");
    String certs = "SSL_CERT_FILE=/certs/all.pem ";
    run("/work/drift", certs + bin + " init -input=false");
    run("/work/drift", certs + bin + " apply -auto-approve -input=false");

    String token = serviceAccount("drift", AccessProfile.preview, Mode.except, "*-prod");
    String action =
        certs
            + "INPUT_MODE=drift INPUT_HOSTNAME="
            + HOST
            + ":"
            + httpsUrl.getPort()
            + " INPUT_ORGANIZATION="
            + ORG
            + " INPUT_WORKSPACE=files INPUT_CLI="
            + bin
            + " INPUT_TOKEN="
            + token
            + " GITHUB_SHA="
            + "d".repeat(40)
            + " GITHUB_OUTPUT=/tmp/action-output"
            + " env -u TF_CLI_CONFIG_FILE bash /action/statedb-terraform.sh";
    UUID files = stackId("files");
    // A targeted refresh would skip most of the workspace, so it is not a drift check.
    Container.ExecResult targeted =
        attempt("/work/drift", "INPUT_PLAN_ARGS=-target=local_file.motd " + action);
    assertNotEquals(0, targeted.getExitCode(), targeted::getStdout);
    Container.ExecResult excluded =
        attempt("/work/drift", "TF_CLI_ARGS_plan=-exclude=local_file.motd " + action);
    assertTrue(
        excluded.getStderr().contains("drift mode checks the whole workspace"),
        excluded::getStderr);

    run("/work/drift", "GITHUB_RUN_ID=1 " + action);
    DriftStatus clean =
        QuarkusTransaction.requiringNew().call(() -> driftStatusFinder.forStack(files));
    assertEquals(DriftStatus.State.IN_SYNC, clean.state());
    assertTrue(run("/work/drift", "cat /tmp/action-output").getStdout().contains("drifted=false"));

    run("/work/drift", "echo changed > /tmp/drift/motd && rm /tmp/action-output");
    run("/work/drift", "GITHUB_RUN_ID=2 " + action);
    DriftStatus drifted =
        QuarkusTransaction.requiringNew().call(() -> driftStatusFinder.forStack(files));
    assertEquals(DriftStatus.State.DRIFTED, drifted.state());
    assertEquals(1, drifted.resources());
    assertTrue(run("/work/drift", "cat /tmp/action-output").getStdout().contains("drifted=true"));
    // A retried job reports the same check rather than a second one.
    run("/work/drift", "GITHUB_RUN_ID=2 " + action);
    assertEquals(
        drifted.checkId(),
        QuarkusTransaction.requiringNew().call(() -> driftStatusFinder.forStack(files)).checkId());
    // The check only read state; the workspace keeps its single applied version.
    assertEquals(1, stateVersions("files"));
    driftMasksValuesThatChangeTheirMarks(bin, action);
  }

  // A fake CLI prints a plan whose values change their marks; a curl wrapper keeps the upload.
  private void driftMasksValuesThatChangeTheirMarks(String bin, String action) throws Exception {
    cli.copyFileToContainer(
        Transferable.of(
            """
            #!/bin/sh
            case $1 in
              plan) for a in "$@"; do case $a in -out=*) : > "${a#-out=}";; esac; done; exit 2 ;;
              show) cat /fake/plan.json ;;
            esac
            """,
            0755),
        "/fake/bin/" + bin);
    cli.copyFileToContainer(
        Transferable.of(
            """
            #!/bin/sh
            for a in "$@"; do case $a in @*/plan.json) cp "${a#@}" /tmp/uploaded.json;; esac; done
            exec /usr/bin/curl "$@"
            """,
            0755),
        "/fake/bin/curl");
    cli.copyFileToContainer(Transferable.of(marksTransitionPlan()), "/fake/plan.json");

    run("/work/drift", "GITHUB_RUN_ID=3 PATH=/fake/bin:$PATH " + action);
    String uploaded = run("/work/drift", "cat /tmp/uploaded.json").getStdout();
    assertTrue(uploaded.contains("VISIBLE-NAME"), uploaded);
    assertTrue(uploaded.contains("[secret]"), uploaded);
    for (String leak :
        List.of(
            "LEAK-GAINS-BEFORE",
            "LEAK-GAINS-AFTER",
            "LEAK-LOSES-BEFORE",
            "LEAK-LOSES-AFTER",
            "LEAK-ARRAY-BEFORE",
            "LEAK-ARRAY-AFTER",
            "LEAK-ARRAY-EXTRA",
            "LEAK-ORDER-A",
            "LEAK-ORDER-B",
            "LEAK-SHAPE",
            "LEAK-OUT-BEFORE",
            "LEAK-OUT-AFTER")) {
      assertFalse(uploaded.contains(leak), leak + " left the runner:\n" + uploaded);
    }
  }

  private static String marksTransitionPlan() {
    return """
    {
      "format_version": "1.2",
      "terraform_version": "1.9.0",
      "resource_drift": [
        {
          "address": "x_thing.gains", "mode": "managed", "type": "x_thing", "name": "gains",
          "provider_name": "registry.terraform.io/x/x",
          "change": {
            "actions": ["update"],
            "before": {"password": "LEAK-GAINS-BEFORE", "name": "VISIBLE-NAME"},
            "after": {"password": "LEAK-GAINS-AFTER", "name": "VISIBLE-NAME"},
            "before_sensitive": {},
            "after_sensitive": {"password": true}
          }
        },
        {
          "address": "x_thing.loses", "mode": "managed", "type": "x_thing", "name": "loses",
          "provider_name": "registry.terraform.io/x/x",
          "change": {
            "actions": ["update"],
            "before": {"token": "LEAK-LOSES-BEFORE"},
            "after": {"token": "LEAK-LOSES-AFTER"},
            "before_sensitive": {"token": true},
            "after_sensitive": {}
          }
        },
        {
          "address": "x_thing.keys", "mode": "managed", "type": "x_thing", "name": "keys",
          "provider_name": "registry.terraform.io/x/x",
          "change": {
            "actions": ["update"],
            "before": {"keys": ["VISIBLE-KEY", "LEAK-ARRAY-BEFORE"]},
            "after": {"keys": ["VISIBLE-KEY", "LEAK-ARRAY-AFTER", "LEAK-ARRAY-EXTRA"]},
            "before_sensitive": {"keys": [false, true]},
            "after_sensitive": {"keys": [false, false, true]}
          }
        },
        {
          "address": "x_thing.order", "mode": "managed", "type": "x_thing", "name": "order",
          "provider_name": "registry.terraform.io/x/x",
          "change": {
            "actions": ["update"],
            "before": {"list": ["LEAK-ORDER-A", "LEAK-ORDER-B"]},
            "after": {"list": ["LEAK-ORDER-B", "LEAK-ORDER-A"]},
            "before_sensitive": {"list": [false, false]},
            "after_sensitive": {"list": [false, true]}
          }
        },
        {
          "address": "x_thing.shape", "mode": "managed", "type": "x_thing", "name": "shape",
          "provider_name": "registry.terraform.io/x/x",
          "change": {
            "actions": ["update"],
            "before": {"k": {"value": "LEAK-SHAPE"}},
            "after": {"k": ["LEAK-SHAPE"]},
            "before_sensitive": {"k": {"value": true}},
            "after_sensitive": {}
          }
        }
      ],
      "output_changes": {
        "out": {
          "actions": ["update"],
          "before": "LEAK-OUT-BEFORE",
          "after": "LEAK-OUT-AFTER",
          "before_sensitive": true,
          "after_sensitive": false
        }
      }
    }
    """;
  }

  private void startCli(DockerImageName image) {
    Testcontainers.exposeHostPorts(httpsUrl.getPort());
    String host = HOST + ":" + httpsUrl.getPort();
    cli =
        new GenericContainer<>(image)
            .withImagePullPolicy(name -> false)
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("sh"))
            .withCommand("-c", "sleep infinity")
            .withEnv("SSL_CERT_FILE", "/certs/ca.pem")
            .withEnv("TF_CLI_CONFIG_FILE", "/certs/cli.tfrc")
            .withEnv("CHECKPOINT_DISABLE", "1")
            .withEnv("TF_IN_AUTOMATION", "1")
            .withCopyFileToContainer(
                MountableFile.forHostPath(KEY_DIR.resolve("ca.pem")), "/certs/ca.pem")
            .withCopyToContainer(
                Transferable.of("credentials \"" + host + "\" {\n  token = \"" + TOKEN + "\"\n}\n"),
                "/certs/cli.tfrc")
            .withCopyToContainer(Transferable.of(cloudConfig(host)), "/work/cloud/main.tf")
            .withCopyToContainer(Transferable.of(tfeConfig(host)), "/work/tfe/main.tf")
            .withCopyToContainer(Transferable.of(edgeConfig(host)), "/work/edge/main.tf")
            .withCopyToContainer(Transferable.of(remoteConfig(host)), "/work/remote/main.tf")
            .withCopyToContainer(Transferable.of(vaultConfig(host)), "/work/vault/main.tf")
            .withCopyToContainer(Transferable.of(driftConfig(host)), "/work/drift/main.tf")
            .withCopyToContainer(Transferable.of(flowConfig(host)), "/work/flow/main.tf")
            .withCopyToContainer(Transferable.of(emptyConfig(host)), "/work/empty/main.tf")
            .withCopyToContainer(Transferable.of(marksConfig(host)), "/work/marks/main.tf")
            .withCopyToContainer(Transferable.of(sandboxConfig(host)), "/work/sandbox/main.tf")
            .withCopyToContainer(
                Transferable.of(migrateConfig(host, false, false)), "/work/migrate/main.tf")
            .withCopyToContainer(
                Transferable.of(restoreConfig(host, false)), "/work/restore/main.tf")
            .withStartupTimeout(Duration.ofMinutes(2));
    cli.start();
  }

  private static String cloudConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "network"
        }
      }
    }

    resource "terraform_data" "net" {
      input = "10.0.0.0/16"
    }

    resource "terraform_data" "slow" {
      provisioner "local-exec" {
        command = "sleep $${SLEEP:-0}"
      }
    }

    output "cidr" {
      value = terraform_data.net.output
    }

    output "password" {
      value     = "hunter2"
      sensitive = true
    }
    """
        .formatted(host, ORG);
  }

  // Pins the provider release whose go-tfe calls the API implements.
  private static String tfeConfig(String host) {
    return """
    terraform {
      required_providers {
        tfe = {
          source  = "hashicorp/tfe"
          version = "0.84.0"
        }
      }
    }

    provider "tfe" {
      hostname     = "%s"
      token        = "%s"
      organization = "%s"
    }

    data "tfe_organization" "this" {}

    resource "tfe_project" "apps" {
      name = "apps"
    }

    resource "tfe_workspace" "consumer" {
      name       = "consumer"
      project_id = tfe_project.apps.id
    }

    data "tfe_workspace_ids" "all" {
      names      = ["*"]
      depends_on = [tfe_workspace.consumer]
    }

    data "tfe_outputs" "network" {
      workspace = "network"
    }

    output "cidr" {
      value = data.tfe_outputs.network.nonsensitive_values.cidr
    }

    output "password" {
      value     = data.tfe_outputs.network.values.password
      sensitive = true
    }

    output "default_project" {
      value = data.tfe_organization.this.default_project_id
    }

    output "ids" {
      value = data.tfe_workspace_ids.all.ids
    }
    """
        .formatted(host, TOKEN, ORG);
  }

  private static String edgeConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name    = "edge"
          project = "platform"
        }
      }
    }

    resource "terraform_data" "edge" {
      input = "edge"
    }
    """
        .formatted(host, ORG);
  }

  private static String flowConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "flow"
        }
      }
    }

    variable "size" {
      default = "1"
    }

    variable "generation" {
      default = "1"
    }

    resource "terraform_data" "app" {
      input            = var.size
      triggers_replace = var.generation
    }
    """
        .formatted(host, ORG);
  }

  // What a Terraform 1.14 `-invoke` plan reads as: an action invocation and no changes.
  private static final String INVOKE_ONLY_CLI =
      """
      #!/bin/sh
      case "$1" in
        plan) for arg in "$@"; do case "$arg" in -out=*) : >"${arg#-out=}" ;; esac; done ;;
        show) echo '{"format_version":"1.2","terraform_version":"1.14.0","applyable":true,\
      "complete":true,"errored":false,"action_invocations":[{"address":"action.terraform_data.ping"}]}' ;;
      esac
      """;

  // One attribute that is sensitive as a whole, or in part, depending on a variable.
  private static String marksConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "marks"
        }
      }
    }

    variable "whole" {
      type = bool
    }

    variable "secret" {
      type = string
    }

    variable "region" {
      type = string
    }

    resource "terraform_data" "cfg" {
      triggers_replace = var.whole ? sensitive({ value = var.secret, region = var.region }) : { value = sensitive(var.secret), region = var.region }
    }
    """
        .formatted(host, ORG);
  }

  // No resources and no outputs: the plan has no resource_changes or output_changes.
  private static String emptyConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "empty"
        }
      }
    }
    """
        .formatted(host, ORG);
  }

  // No workspaces block: a sandbox's name comes from TF_WORKSPACE.
  private static String sandboxConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
      }
    }

    variable "size" {
      default = "1"
    }

    resource "terraform_data" "app" {
      input = var.size
    }
    """
        .formatted(host, ORG);
  }

  private static String driftConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "files"
        }
      }
      required_providers {
        local = {
          source  = "hashicorp/local"
          version = "~> 2.5"
        }
      }
    }

    resource "local_file" "motd" {
      filename = "/tmp/drift/motd"
      content  = "hello"
    }
    """
        .formatted(host, ORG);
  }

  // OpenTofu client-side state encryption over the cloud backend.
  private static String vaultConfig(String host) {
    return """
    terraform {
      cloud {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          name = "vault"
        }
      }
      encryption {
        key_provider "pbkdf2" "main" {
          passphrase = "terraform-cli-smoke-passphrase"
        }
        method "aes_gcm" "main" {
          keys = key_provider.pbkdf2.main
        }
        state {
          method = method.aes_gcm.main
        }
      }
    }

    resource "terraform_data" "net" {
      input = "10.9.0.0/16"
    }

    resource "terraform_data" "secret" {
      input = sensitive("attr-secret")
    }

    output "cidr" {
      value = terraform_data.net.output
    }

    output "password" {
      value     = "hunter2"
      sensitive = true
    }
    """
        .formatted(host, ORG);
  }

  private static String remoteConfig(String host) {
    return """
    terraform {
      backend "remote" {
        hostname     = "%s"
        organization = "%s"
        workspaces {
          prefix = "app-"
        }
      }
    }

    resource "terraform_data" "marker" {
      input = "remote"
    }
    """
        .formatted(host, ORG);
  }

  private Container.ExecResult run(String dir, String command) throws Exception {
    Container.ExecResult result = attempt(dir, command);
    assertEquals(
        0,
        result.getExitCode(),
        () -> command + "\nstdout:\n" + result.getStdout() + "\nstderr:\n" + result.getStderr());
    return result;
  }

  private Container.ExecResult attempt(String dir, String command) throws Exception {
    return cli.execInContainer("sh", "-c", "cd " + dir + " && " + command);
  }

  private void awaitLocked(String workspace) throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofMinutes(2));
    while (Instant.now().isBefore(deadline)) {
      if (lockCount(workspace) > 0) {
        return;
      }
      Thread.sleep(250);
    }
    fail("workspace " + workspace + " was never locked");
  }

  private long lockCount(String workspace) {
    return QuarkusTransaction.requiringNew()
        .call(() -> StackLock.count("stackId = ?1 and updateId is null", stackId(workspace)));
  }

  private long stateVersions(String workspace) {
    return QuarkusTransaction.requiringNew()
        .call(() -> TofuStateVersion.count("stackId", stackId(workspace)));
  }

  // Every event the plan recorded, as the console and PR report read them.
  private String planEvents(String plan) {
    return QuarkusTransaction.requiringNew()
        .call(
            () ->
                UpdateEvent.<UpdateEvent>list("updateId", UUID.fromString(plan)).stream()
                    .map(e -> e.payload.toString())
                    .collect(Collectors.joining(" ")));
  }

  private String latestApplyPlan(String workspace, String key) {
    return latestApply(workspace, "plan", key);
  }

  // The latest apply's run as the console reads it from its state and the plan it applied.
  private RunChanges.ResourceChange latestApplyChange(String workspace, String name) {
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              StackUpdate update =
                  StackUpdate.<StackUpdate>find(
                          "stackId = ?1 and dryRun = false order by version desc",
                          stackId(workspace))
                      .firstResult();
              return rules
                  .stateChanges(lookup.byName(ORG, workspace).orElseThrow(), update, 8)
                  .orElseThrow()
                  .changed()
                  .stream()
                  .filter(change -> change.name().equals(name))
                  .findFirst()
                  .orElseThrow();
            });
  }

  private String latestApplyEnvironment(String workspace, String key) {
    return latestApply(workspace, "environment", key);
  }

  private String latestApply(String workspace, String section, String key) {
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              StackUpdate update =
                  StackUpdate.<StackUpdate>find(
                          "stackId = ?1 and dryRun = false order by version desc",
                          stackId(workspace))
                      .firstResult();
              return update.metadata.get(section) instanceof Map<?, ?> values
                      && values.get(key) != null
                  ? values.get(key).toString()
                  : null;
            });
  }

  private String latestRuntime(String workspace) {
    return QuarkusTransaction.requiringNew()
        .call(
            () ->
                StackUpdate.<StackUpdate>findById(
                        TofuStateVersion.current(stackId(workspace)).orElseThrow().updateId)
                    .runtime);
  }

  // The workspace's newest state version.
  private TofuStateVersion latest(String workspace) {
    return QuarkusTransaction.requiringNew()
        .call(() -> TofuStateVersion.current(stackId(workspace)).orElseThrow());
  }

  private UUID stackId(String workspace) {
    return lookup.byName(ORG, workspace).orElseThrow().stackId();
  }

  private String tag(String workspace, String key) {
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              Map<String, String> tags = Stack.<Stack>findById(stackId(workspace)).tags;
              return tags == null ? null : tags.get(key);
            });
  }

  private String projectOf(String workspace) {
    return QuarkusTransaction.requiringNew()
        .call(() -> lookup.byName(ORG, workspace).orElseThrow().projectName());
  }

  private List<String> workspaceNames() {
    return QuarkusTransaction.requiringNew()
        .call(
            () ->
                Stack.<Stack>list(
                        "orgId = ?1 order by name",
                        Organization.<Organization>find("name", ORG).firstResult().id)
                    .stream()
                    .map(stack -> stack.name)
                    .toList());
  }

  // A service account of the org with the given access and stack scope; returns its token.
  private String serviceAccount(String name, AccessProfile profile, Mode mode, String... patterns) {
    StackScope scope = StackScope.parse(mode, List.of(patterns));
    return QuarkusTransaction.requiringNew()
        .call(
            () -> {
              Organization org = Organization.find("name", ORG).firstResult();
              return serviceAccounts.create(org.id, name, 30, profile, scope, null).rawToken();
            });
  }

  private void cleanup() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              em.createNativeQuery(
                      "DELETE FROM users WHERE id IN (SELECT m.user_id FROM org_members m"
                          + " JOIN organizations o ON o.id = m.org_id"
                          + " WHERE o.name = ?1 AND m.role = 'service')")
                  .setParameter(1, ORG)
                  .executeUpdate();
              em.createNativeQuery("DELETE FROM organizations WHERE name = ?1")
                  .setParameter(1, ORG)
                  .executeUpdate();
              em.createNativeQuery("DELETE FROM users WHERE iss = ?1")
                  .setParameter(1, ISS)
                  .executeUpdate();
            });
  }

  /** Serves HTTPS on a random port with a self-signed certificate for the container host name. */
  public static final class Tls implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
      Path keystore = KEY_DIR.resolve("server.p12");
      generateCertificate(keystore);
      return Map.of(
          "quarkus.http.ssl.certificate.key-store-file", keystore.toAbsolutePath().toString(),
          "quarkus.http.ssl.certificate.key-store-password", "changeit",
          "quarkus.http.test-ssl-port", "0",
          "quarkus.http.insecure-requests", "enabled");
    }

    private static void generateCertificate(Path keystore) {
      try {
        Files.createDirectories(KEY_DIR);
        Files.deleteIfExists(keystore);
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        keytool(
            keytool.toString(),
            "-genkeypair",
            "-alias",
            "statedb",
            "-keyalg",
            "EC",
            "-groupname",
            "secp256r1",
            "-validity",
            "2",
            "-dname",
            "CN=" + HOST,
            "-ext",
            "SAN=dns:" + HOST,
            "-storetype",
            "PKCS12",
            "-keystore",
            keystore.toString(),
            "-storepass",
            "changeit");
        keytool(
            keytool.toString(),
            "-exportcert",
            "-rfc",
            "-alias",
            "statedb",
            "-keystore",
            keystore.toString(),
            "-storepass",
            "changeit",
            "-file",
            KEY_DIR.resolve("ca.pem").toString());
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    private static void keytool(String... command) throws IOException {
      try {
        Process process = new ProcessBuilder(command).inheritIO().start();
        if (process.waitFor() != 0) {
          throw new IllegalStateException("keytool failed: " + String.join(" ", command));
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
  }
}
