package app.statedb.pulumiclismoke;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.testsupport.RepoRoot;
import app.statedb.testsupport.TestIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;
import org.testcontainers.utility.MountableFile;

/**
 * Real-CLI coverage for {@code tools/pulumi/migrate/pulumi-cloud-to-statedb}. Pulumi Cloud is not
 * reachable from tests, so a second statedb organization stands in for it: both speak the same
 * service API and the same {@code service} secrets provider, which is all the script relies on. The
 * source org and the target org have separate users and tokens, so a credential that leaks across
 * the script's two sides fails authorization instead of passing silently.
 *
 * <pre>
 *   export, provider rewrite, import, config re-encryption, verify   migratesStackWithSecrets
 *   ledger skip on re-run, source left untouched                    migratesStackWithSecrets
 *   passphrase backup readable by a stock DIY backend                migratesStackWithSecrets
 * </pre>
 */
@QuarkusTest
class CloudMigrationSmokeIT extends PulumiSmokeBase {

  private static final String SOURCE_ORG = "cloudco";
  private static final String SOURCE_TOKEN = "pulumi-cli-smoke-source-token";
  private static final String SOURCE_ISS = "local:pulumi-cli-smoke-source";
  private static final String PROJECT = "migrate-smoke";
  private static final String API_KEY = "-config secret with a leading dash";
  private static final String BACKUP_PASSPHRASE = "migration-backup-passphrase";
  private static final String SCRIPT = "/opt/migrate/pulumi-cloud-to-statedb";

  // The Pulumi image ships without jq; fetch a pinned release for the script.
  private static final String JQ_VERSION = "jq-1.7.1";
  private static final String JQ_SHA256_AMD64 =
      "5942c9b0934e510ee61eb3e30273f1b3fe2590df93933a93d7c58b81d19c8ff5";
  private static final String JQ_SHA256_ARM64 =
      "4dd2d8a0661df0b22f1bb9a1f9830f06b6f3b8f7d91211a1ef5d7c4f06a8b4a5";

  private static final String SOURCE_HOME = "/tmp/pulumi-home";
  private static final String STATEDB_HOME = "/tmp/statedb-home";

  @BeforeEach
  void seedSourceOrg() {
    cleanupSourceOrg();
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              Organization org = new Organization();
              org.name = SOURCE_ORG;
              org.displayName = SOURCE_ORG;
              org.persistAndFlush();

              User user = new User();
              user.iss = SOURCE_ISS;
              user.sub = SOURCE_ORG;
              user.email = "cloudco@example.com";
              user.displayName = "Cloud Source User";
              user.persistAndFlush();

              OrgMember member = new OrgMember();
              member.orgId = org.id;
              member.userId = user.id;
              member.role = OrgMember.Role.owner;
              member.persistAndFlush();

              ApiToken token = new ApiToken();
              token.tokenHash = TestIdentity.sha256Hex(SOURCE_TOKEN);
              token.userId = user.id;
              token.kind = ApiToken.Kind.oidc;
              token.expiresAt = Instant.now().plusSeconds(60 * 60);
              token.description = "pulumi cli smoke migration source";
              token.persistAndFlush();
            });
  }

  @AfterEach
  void cleanupSourceOrg() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              em.createNativeQuery("DELETE FROM organizations WHERE name = ?1")
                  .setParameter(1, SOURCE_ORG)
                  .executeUpdate();
              em.createNativeQuery("DELETE FROM users WHERE iss = ?1 AND sub = ?2")
                  .setParameter(1, SOURCE_ISS)
                  .setParameter(2, SOURCE_ORG)
                  .executeUpdate();
            });
  }

  @Test
  void migratesStackWithSecrets() throws Exception {
    String backendUrl = exposeBackend();
    pulumi =
        singleProjectContainer(project())
            .withCopyFileToContainer(
                MountableFile.forHostPath(
                    RepoRoot.get().resolve("tools/pulumi/migrate/pulumi-cloud-to-statedb"), 0755),
                SCRIPT);
    pulumi.start();
    execResult(installJq());
    execResult("mkdir -p /tmp/backup");

    // The "Pulumi Cloud" side: a stack in the source org with a secret output and a secret
    // config value, created with the source user's own login.
    String asSource = "PULUMI_ACCESS_TOKEN=" + SOURCE_TOKEN + " ";
    String sourceStack = SOURCE_ORG + "/" + PROJECT + "/" + STACK;
    execResult(asSource + "pulumi login " + backendUrl);
    execResult(asSource + "pulumi stack init " + sourceStack);
    execResult(
        "printf '%s' '"
            + API_KEY
            + "' | "
            + asSource
            + "pulumi config set --secret --stack "
            + sourceStack
            + " -- apiKey");
    execResult(
        asSource + "pulumi up --yes --non-interactive --skip-preview --stack " + sourceStack);
    execResult(asSource + "pulumi stack tag set vcs:owner acme --stack " + sourceStack);
    execResult(asSource + "pulumi stack tag set vcs:repo infra --stack " + sourceStack);
    JsonNode sourceBefore = sourceCheckpoint(asSource, sourceStack);
    String password =
        execJson(asSource + "pulumi stack output --json --show-secrets --stack " + sourceStack)
            .required("password")
            .asText();

    // The container's ambient PULUMI_ACCESS_TOKEN is the target user's token. The script must
    // quarantine it; leaking it into a source call would fail authorization.
    String migrate =
        "PATH=/tmp/bin:$PATH PULUMI_HOME="
            + SOURCE_HOME
            + " PULUMI_CLOUD_TOKEN="
            + SOURCE_TOKEN
            + " STATEDB_TOKEN="
            + rawToken
            + " PULUMI_BACKUP_PASSPHRASE="
            + BACKUP_PASSPHRASE
            + " "
            + SCRIPT
            + " --source-backend "
            + backendUrl
            + " --backend "
            + backendUrl
            + " --source-org "
            + SOURCE_ORG
            + " --target-org "
            + ORG
            + " --pulumi-home "
            + STATEDB_HOME
            + " --backup-url file:///tmp/backup --yes";
    Container.ExecResult first = execAllowingFailure(migrate);
    assertEquals(0, first.getExitCode(), () -> describe(first));
    assertContains(first.getStdout(), "imported 1, skipped 0, failed 0");
    assertContains(first.getStdout(), "Backup: 1 stack(s) written");

    String asTarget = "PULUMI_HOME=" + STATEDB_HOME + " PULUMI_ACCESS_TOKEN=" + rawToken + " ";
    String targetStack = ORG + "/" + PROJECT + "/" + STACK;
    JsonNode tags = execJson(asTarget + "pulumi stack tag ls --json --stack " + targetStack);
    assertEquals("acme", tags.required("vcs:owner").asText());
    assertEquals("infra", tags.required("vcs:repo").asText());
    JsonNode imported =
        execJson(asTarget + "pulumi stack export --show-secrets --stack " + targetStack);
    JsonNode provider = imported.required("deployment").required("secrets_providers");
    assertEquals("service", provider.required("type").asText());
    assertEquals(ORG, provider.required("state").required("owner").asText());
    assertTrue(
        imported.toString().contains(password),
        () -> "the secret output should survive the migration:\n" + imported);
    assertContains(
        execResult(asTarget + "pulumi config get apiKey --stack " + targetStack).getStdout(),
        API_KEY);
    execResult("ls /workspace/Pulumi.dev.yaml.bak.*");

    // The migrated stack must be a no-op for the program that produced it.
    execResult("cp -r " + SOURCE_HOME + "/plugins " + STATEDB_HOME + "/plugins");
    execResult(
        asTarget + "pulumi preview --expect-no-changes --non-interactive --stack " + targetStack);

    // The source is only read.
    JsonNode sourceAfter = sourceCheckpoint(asSource, sourceStack);
    assertEquals(sourceBefore, sourceAfter, "the source stack must not change");
    assertNotEquals(
        0,
        execAllowingFailure(asSource + "pulumi config get apiKey --stack " + sourceStack)
            .getExitCode(),
        "the repository's config now belongs to statedb; the source cannot decrypt it");

    // The backup is a plain passphrase-encrypted DIY backend.
    JsonNode backup =
        execJson(
            "PULUMI_HOME=/tmp/backup-reader PULUMI_BACKEND_URL=file:///tmp/backup"
                + " PULUMI_CONFIG_PASSPHRASE="
                + BACKUP_PASSPHRASE
                + " pulumi stack export --show-secrets --stack "
                + STACK);
    assertEquals(
        "passphrase",
        backup.required("deployment").required("secrets_providers").required("type").asText());
    assertTrue(
        backup.toString().contains(password),
        () -> "the backup should decrypt with the backup passphrase:\n" + backup);

    Container.ExecResult second = execAllowingFailure(migrate);
    assertEquals(0, second.getExitCode(), () -> describe(second));
    assertContains(second.getStdout(), "imported 0, skipped 1, failed 0");
  }

  private JsonNode sourceCheckpoint(String asSource, String stack) throws Exception {
    JsonNode checkpoint = execJson(asSource + "pulumi stack export --stack " + stack);
    // Journal replay stamps the manifest with the export time.
    ((ObjectNode) checkpoint.at("/deployment/manifest")).remove("time");
    return checkpoint;
  }

  private static String describe(Container.ExecResult result) {
    return "stdout:\n" + result.getStdout() + "\nstderr:\n" + result.getStderr();
  }

  private static String installJq() {
    return """
        mkdir -p /tmp/bin && case $(uname -m) in \
          x86_64) arch=amd64 sum=%s ;; \
          aarch64|arm64) arch=arm64 sum=%s ;; \
          *) echo "unsupported arch $(uname -m)"; exit 1 ;; \
        esac && \
        curl -fsSL -o /tmp/bin/jq \
          https://github.com/jqlang/jq/releases/download/%s/jq-linux-$arch && \
        echo "$sum  /tmp/bin/jq" | sha256sum -c - && chmod 0755 /tmp/bin/jq
        """
        .formatted(JQ_SHA256_AMD64, JQ_SHA256_ARM64, JQ_VERSION);
  }

  // Provider-backed secret output plus a secret config value, the two places secrets live.
  private static String project() {
    return """
        name: %s
        runtime: yaml
        description: Smoke project for the Pulumi Cloud migration script.
        configuration:
          apiKey:
            type: string
            secret: true
        resources:
          pw:
            type: random:RandomPassword
            properties:
              length: 24
              special: false
        outputs:
          password: ${pw.result}
          apiKey: ${apiKey}
        """
        .formatted(PROJECT);
  }
}
