package app.statedb.testsupport.pulumi;

import app.statedb.testsupport.RepoRoot;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;

/**
 * Asserts that a deployment produced by state-db passes Pulumi's own {@code
 * snapshot.VerifyIntegrity} rules — i.e. it is a deployment the Pulumi CLI itself would agree to
 * load. Backed by {@code tools/pulumi/verify}, a small Go binary pinned to the same Pulumi SDK
 * version as the recorder fixtures.
 *
 * <p>Prefers running the locally compiled Go binary directly (piping JSON over stdin) when {@code
 * go} is available on {@code PATH}, falling back to the Testcontainers Docker image otherwise.
 *
 * <p>Accepts either a raw {@code DeploymentV3} object or the {@code pulumi stack export} envelope.
 * Do not feed it recorder fixtures: fixture normalization rewrites resource ids inconsistently and
 * trips the unknown-provider rule (see {@code tools/pulumi/verify/README.md}). Verify live output.
 */
public final class PulumiDeploymentAssert {

  private static final String VERIFIER_CONTEXT = "tools/pulumi/verify";

  private static final class LocalBinary {
    static final Path PATH = buildIfGoAvailable();

    private static Path buildIfGoAvailable() {
      Path verifierDir = RepoRoot.get().resolve(VERIFIER_CONTEXT);
      if (!Files.isDirectory(verifierDir)) {
        return null;
      }
      try {
        Path binary = Files.createTempFile("statedb-pulumi-verify-", "");
        binary.toFile().deleteOnExit();
        ProcessBuilder build =
            new ProcessBuilder("go", "build", "-o", binary.toString(), ".")
                .directory(verifierDir.toFile());
        ProcessResult result = runProcess(build, null, 120);
        if (result.timedOut()) {
          Files.deleteIfExists(binary);
          return null;
        }
        if (result.exitCode() != 0) {
          Files.deleteIfExists(binary);
          throw new IllegalStateException(
              "go build failed for " + VERIFIER_CONTEXT + ": " + result.output());
        }
        return binary;
      } catch (IOException e) {
        return null;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted while building " + VERIFIER_CONTEXT, e);
      }
    }
  }

  private static class ContainerHolder {
    static final GenericContainer<?> VERIFIER = start();

    private static GenericContainer<?> start() {
      GenericContainer<?> container =
          new GenericContainer<>(
              new ImageFromDockerfile("statedb-pulumi-verify:latest", false)
                  .withFileFromPath(".", RepoRoot.get().resolve(VERIFIER_CONTEXT)));
      container.start();
      return container;
    }
  }

  private PulumiDeploymentAssert() {}

  /** Fails with the violated integrity rule if Pulumi would refuse to load this deployment. */
  public static void assertIntegrityPasses(JsonNode deployment) {
    Result result = verify(deployment);
    if (result.exitCode() != 0) {
      throw new AssertionError(
          "expected deployment to pass Pulumi integrity verification but it failed:\n"
              + result.message()
              + "\ndeployment:\n"
              + deployment.toPrettyString());
    }
  }

  /** Asserts the deployment violates integrity and the failing rule mentions {@code rulePart}. */
  public static void assertIntegrityFails(JsonNode deployment, String rulePart) {
    Result result = verify(deployment);
    if (result.exitCode() != 1) {
      throw new AssertionError(
          "expected deployment to fail Pulumi integrity verification (exit 1) but got exit "
              + result.exitCode()
              + ": "
              + result.message());
    }
    if (!result.message().contains(rulePart)) {
      throw new AssertionError(
          "expected integrity failure mentioning \""
              + rulePart
              + "\" but the rule was:\n"
              + result.message());
    }
  }

  private static Result verify(JsonNode deployment) {
    byte[] payload = deployment.toString().getBytes(StandardCharsets.UTF_8);
    if (LocalBinary.PATH != null) {
      return verifyLocal(LocalBinary.PATH, payload);
    }
    return verifyInContainer(payload);
  }

  private static Result verifyLocal(Path binary, byte[] payload) {
    try {
      ProcessResult result = runProcess(new ProcessBuilder(binary.toString()), payload, 30);
      if (result.timedOut()) {
        throw new IllegalStateException("integrity verifier timed out");
      }
      String message = result.output().strip();
      if (result.exitCode() == 2) {
        throw new AssertionError("integrity verifier could not parse the deployment: " + message);
      }
      return new Result(result.exitCode(), message);
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("could not run local integrity verifier", e);
    }
  }

  private record ProcessResult(boolean timedOut, int exitCode, String output) {}

  private static ProcessResult runProcess(
      ProcessBuilder builder, byte[] stdinPayload, long timeoutSeconds)
      throws IOException, InterruptedException {
    Process proc = builder.redirectErrorStream(true).start();
    AtomicReference<byte[]> output = new AtomicReference<>(new byte[0]);
    Thread reader =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (InputStream in = proc.getInputStream()) {
                    output.set(in.readAllBytes());
                  } catch (IOException ignored) {
                    // Process terminated or stream closed on timeout.
                  }
                });
    Thread writer =
        Thread.ofVirtual()
            .start(
                () -> {
                  try (OutputStream stdin = proc.getOutputStream()) {
                    if (stdinPayload != null) {
                      stdin.write(stdinPayload);
                    }
                  } catch (IOException ignored) {
                    // Process exited early or was destroyed on timeout.
                  }
                });
    boolean completed = false;
    try {
      completed = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
      if (!completed) {
        return new ProcessResult(true, -1, new String(output.get(), StandardCharsets.UTF_8));
      }
      writer.join(1_000);
      reader.join(5_000);
      return new ProcessResult(
          false, proc.exitValue(), new String(output.get(), StandardCharsets.UTF_8));
    } finally {
      if (!completed) {
        proc.destroyForcibly();
        boolean interrupted = Thread.interrupted();
        try {
          proc.waitFor(5, TimeUnit.SECONDS);
          writer.join(1_000);
          reader.join(1_000);
        } catch (InterruptedException ignored) {
          interrupted = true;
        } finally {
          if (interrupted) {
            Thread.currentThread().interrupt();
          }
        }
      }
    }
  }

  private static Result verifyInContainer(byte[] payload) {
    String path = "/tmp/" + UUID.randomUUID() + ".json";
    try {
      ContainerHolder.VERIFIER.copyFileToContainer(Transferable.of(payload), path);
      Container.ExecResult exec = ContainerHolder.VERIFIER.execInContainer("verify", path);
      String message = (exec.getStdout() + exec.getStderr()).strip();
      if (exec.getExitCode() == 2) {
        throw new AssertionError("integrity verifier could not parse the deployment: " + message);
      }
      return new Result(exec.getExitCode(), message);
    } catch (IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("could not run integrity verifier container", e);
    }
  }

  private record Result(int exitCode, String message) {}
}
