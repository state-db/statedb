package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuWorkspaceLookup;
import app.statedb.persistence.update.StackUpdate;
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

  @Inject TofuWorkspaceLookup lookup;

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
            .withCopyToContainer(Transferable.of(edgeConfig(host)), "/work/edge/main.tf")
            .withCopyToContainer(Transferable.of(remoteConfig(host)), "/work/remote/main.tf")
            .withCopyToContainer(Transferable.of(vaultConfig(host)), "/work/vault/main.tf")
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
