package app.statedb.tofuapi;

import app.statedb.persistence.PersistenceExceptions;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuPlan;
import app.statedb.persistence.tofu.TofuPlanRecorder;
import app.statedb.persistence.tofu.TofuWorkspaceRepository;
import app.statedb.persistence.tofu.TofuWorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Locale;
import java.util.regex.Pattern;

/** Drift checks from CI: the masked {@code resource_drift} and {@code output_changes} of a plan. */
@Path("/tfe/api/v2/organizations/{org}/workspaces/{workspace}/drift-checks")
public class TfeDriftChecksResource {

  private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}");
  private static final Pattern RUN = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
  private static final int MAX_MESSAGE = 1024;

  @Inject AuthorizedResource authorized;
  @Inject CurrentPrincipal currentPrincipal;
  @Inject TofuPlanRecorder recorder;
  @Inject TofuWorkspaceRules rules;
  @Inject TfeRepresentations representations;
  @Inject CiRunLinks ciRuns;

  /** Records a drift check. */
  @POST
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:RecordPlan", loader = TofuWorkspaceEntityLoader.class)
  public Response upload(
      byte[] body,
      @QueryParam("cli") String cli,
      @QueryParam("commit") String commit,
      @QueryParam("run") String run,
      @QueryParam("repository") String repository,
      @QueryParam("vcs-host") String vcsHost,
      @QueryParam("message") String message,
      @QueryParam("run-url") String runUrl,
      @QueryParam("workflow") String workflow,
      @QueryParam("job") String job) {
    StackRef ref = authorized.subject(StackRef.class);
    TofuPlan plan =
        TofuPlan.parseRefreshOnly(body == null ? new byte[0] : body)
            .orElseThrow(
                () ->
                    JsonApi.failure(
                        422,
                        "invalid drift check",
                        "expected the output of terraform show -json for a refresh-only plan"));
    if (cli != null && !cli.equals("terraform") && !cli.equals("opentofu")) {
      throw JsonApi.failure(422, "invalid cli", "cli must be terraform or opentofu");
    }
    if (commit != null && !COMMIT.matcher(commit).matches()) {
      throw JsonApi.failure(422, "invalid commit", "commit must be a full commit SHA");
    }
    if (run != null && !RUN.matcher(run).matches()) {
      throw JsonApi.failure(
          422, "invalid run", "run must be 1 to 128 letters, digits, '.', '_', ':' or '-'");
    }
    if (repository != null && !TofuWorkspaceRepository.isRepository(repository)) {
      throw JsonApi.failure(422, "invalid repository", "repository must be owner/name");
    }
    if (message != null && message.length() > MAX_MESSAGE) {
      message = message.substring(0, MAX_MESSAGE);
    }
    // Run numbers repeat across repositories and hosts, so a retry is a repeat of all three.
    String retryKey =
        run == null || repository == null
            ? run
            : CiRunLinks.clientHost(vcsHost)
                    .orElseThrow(
                        () ->
                            JsonApi.failure(
                                422, "invalid vcs-host", "vcs-host must be a host name"))
                + "/"
                + repository.toLowerCase(Locale.ROOT)
                + "/"
                + run;
    AuthenticatedPrincipal principal = currentPrincipal.get();
    TofuPlanRecorder.Source source =
        new TofuPlanRecorder.Source(
            cli == null ? "terraform" : cli,
            commit == null ? null : commit.toLowerCase(Locale.ROOT),
            null,
            null,
            null,
            message,
            ciRuns.fromClient(ref.orgId(), runUrl, workflow, job),
            null,
            null);
    StackUpdate check = retryingDuplicate(ref, principal, plan, source, retryKey);

    ObjectNode resource = JsonApi.resource("drift-checks", check.id.toString());
    ObjectNode attributes = JsonApi.attributes(resource);
    int resources = check.driftedResources == null ? 0 : check.driftedResources;
    int outputs = check.driftedOutputs == null ? 0 : check.driftedOutputs;
    attributes.put("drifted", resources + outputs > 0);
    attributes.put("drifted-resources", resources);
    attributes.put("drifted-outputs", outputs);
    attributes.put("report", representations.report(ref, check));
    resource.putObject("links").put("console", rules.runConsolePath(ref, check));
    return JsonApi.document(201, resource);
  }

  // Two uploads for one run at once: the loser's insert hits the idempotency index and retries.
  private StackUpdate retryingDuplicate(
      StackRef ref,
      AuthenticatedPrincipal principal,
      TofuPlan plan,
      TofuPlanRecorder.Source source,
      String run) {
    try {
      return record(ref, principal, plan, source, run);
    } catch (PersistenceException e) {
      if (run == null || !PersistenceExceptions.isUniqueViolation(e)) {
        throw e;
      }
      return record(ref, principal, plan, source, run);
    }
  }

  private StackUpdate record(
      StackRef ref,
      AuthenticatedPrincipal principal,
      TofuPlan plan,
      TofuPlanRecorder.Source source,
      String run) {
    return recorder.recordDriftCheck(
        ref.stackId(),
        ref.stackName(),
        principal.userId(),
        principal.apiTokenId(),
        plan,
        source,
        run);
  }
}
