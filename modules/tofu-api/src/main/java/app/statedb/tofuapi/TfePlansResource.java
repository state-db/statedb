package app.statedb.tofuapi;

import app.statedb.persistence.PersistenceExceptions;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.authz.TofuWorkspaceEntityLoader;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuPlan;
import app.statedb.persistence.tofu.TofuPlanRecorder;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuWorkspaceRepository;
import app.statedb.persistence.tofu.TofuWorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Plans and applies from CI, which HCP Terraform has no route for: a state-db addition. */
@Path("/tfe/api/v2/organizations/{org}/workspaces/{workspace}/plans")
public class TfePlansResource {

  private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}");
  private static final int MAX_MESSAGE = 1024;

  @Inject AuthorizedResource authorized;
  @Inject CurrentPrincipal currentPrincipal;
  @Inject TofuPlanRecorder recorder;
  @Inject TofuWorkspaceRules rules;
  @Inject TfeRepresentations representations;
  @Inject StackReadAuthorizer readAuthorizer;
  @Inject TofuWorkspaceRepository repositories;
  @Inject CiRunLinks ciRuns;

  /** Records a plan for review, or with {@code verify=true} a plan made just before an apply. */
  @POST
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:RecordPlan", loader = TofuWorkspaceEntityLoader.class)
  public Response upload(
      byte[] body,
      @QueryParam("cli") String cli,
      @QueryParam("commit") String commit,
      @QueryParam("pull-request") Long pullRequest,
      @QueryParam("repository") String repository,
      @QueryParam("vcs-host") String vcsHost,
      @QueryParam("message") String message,
      @QueryParam("verify") boolean verify,
      @QueryParam("plan") String reviewedPlan,
      @QueryParam("head") String head,
      @QueryParam("run-url") String runUrl,
      @QueryParam("workflow") String workflow,
      @QueryParam("job") String job) {
    StackRef ref = authorized.subject(StackRef.class);
    TofuPlan plan =
        TofuPlan.parse(body == null ? new byte[0] : body)
            .orElseThrow(
                () ->
                    JsonApi.failure(
                        422, "invalid plan", "expected the output of terraform show -json"));
    if (cli != null && !cli.equals("terraform") && !cli.equals("opentofu")) {
      throw JsonApi.failure(422, "invalid cli", "cli must be terraform or opentofu");
    }
    requireValid(commit, pullRequest);
    if (repository != null && !TofuWorkspaceRepository.isRepository(repository)) {
      throw JsonApi.failure(422, "invalid repository", "repository must be owner/name");
    }
    UUID promoted = reviewedPlan == null ? null : planId(reviewedPlan);
    if (!verify && (promoted != null || head != null)) {
      throw JsonApi.failure(422, "invalid verify", "plan and head need verify=true");
    }
    if (verify && (pullRequest == null) == (promoted == null)) {
      throw JsonApi.failure(
          422, "invalid verify", "verify needs either the pull-request or the plan reviewed");
    }
    if (head != null && (pullRequest == null || !COMMIT.matcher(head).matches())) {
      throw JsonApi.failure(
          422, "invalid head", "head must be the full commit SHA of the pull-request's head");
    }
    AuthenticatedPrincipal principal = currentPrincipal.get();
    if (verify && !readAuthorizer.permits(ref, principal, "stack:Lock")) {
      throw new AuthorizationDeniedException("stack:Lock");
    }
    if (message != null && message.length() > MAX_MESSAGE) {
      message = message.substring(0, MAX_MESSAGE);
    }
    // A repository on a host the organization does not connect is dropped, as a run link is.
    String host = ciRuns.host(ref.orgId(), vcsHost).orElse(null);
    TofuPlanRecorder.Source source =
        new TofuPlanRecorder.Source(
            cli == null ? "terraform" : cli,
            commit == null ? null : commit.toLowerCase(Locale.ROOT),
            pullRequest,
            host == null ? null : repository,
            host,
            message,
            ciRuns.fromClient(ref.orgId(), runUrl, workflow, job),
            repository == null ? null : clientHost(vcsHost) + "/" + repository,
            CiRunLinks.run(runUrl, clientHost(vcsHost)));
    TofuPlanRecorder.Target target =
        new TofuPlanRecorder.Target(promoted, head == null ? null : head.toLowerCase(Locale.ROOT));
    TofuPlanRecorder.Recorded recorded =
        retryingDuplicate(
            () ->
                verify
                    ? recorder.verify(
                        ref.stackId(),
                        ref.stackName(),
                        principal.userId(),
                        principal.apiTokenId(),
                        plan,
                        source,
                        target)
                    : recorder.record(
                        ref.stackId(),
                        ref.stackName(),
                        principal.userId(),
                        principal.apiTokenId(),
                        plan,
                        source));

    ObjectNode resource = JsonApi.resource("plans", recorded.update().id.toString());
    ObjectNode attributes = JsonApi.attributes(resource);
    attributes.put("report", representations.report(ref, recorded.update()));
    attributes.put("report-queued", recorded.reportQueued());
    ObjectNode links = resource.putObject("links");
    links.put("console", rules.runConsolePath(ref, recorded.update()));
    if (verify) {
      attributes.put("matches", recorded.matches());
      recorded.reviewed().ifPresent(r -> links.put("reviewed", rules.runConsolePath(ref, r)));
      // CI reports where an already applied plan went instead of applying it again.
      recorded
          .appliedBy()
          .ifPresent(
              applied -> {
                attributes.put("applied-version", applied.version);
                if (applied.metadata != null
                    && applied.metadata.get("environment") instanceof Map<?, ?> env
                    && env.get("git.head") instanceof String appliedHead) {
                  attributes.put("applied-commit", appliedHead);
                }
                links.put("applied", rules.runConsolePath(ref, applied));
                rules.ciRun(ref, applied).ifPresent(run -> links.put("applied-ci-run", run.url()));
              });
      if (recorded.refusal() != null) {
        ObjectNode document = JsonNodeFactory.instance.objectNode();
        ObjectNode error = document.putArray("errors").addObject();
        error.put("status", "409");
        error.put(
            "title",
            switch (recorded.refusal()) {
              case ALREADY_APPLIED -> "plan already applied";
              case CLAIMED -> "plan already approved";
              default -> "plan not reviewed";
            });
        error.put("detail", refusalDetail(recorded, pullRequest, promoted, target));
        document.set("data", resource);
        return Response.status(409).type(JsonApi.MEDIA_TYPE).entity(document).build();
      }
    }
    return JsonApi.document(201, resource);
  }

  private static String refusalDetail(
      TofuPlanRecorder.Recorded recorded,
      Long pullRequest,
      UUID promoted,
      TofuPlanRecorder.Target target) {
    String reviewed =
        promoted != null ? "plan " + promoted : "the plan reviewed on pull request #" + pullRequest;
    return switch (recorded.refusal()) {
      case NOT_REVIEWED ->
          promoted != null
              ? "plan " + promoted + " is not a plan reviewed on this workspace"
              : "no plan was reviewed on pull request #" + pullRequest;
      case PULL_REQUEST_PLAN ->
          reviewed
              + " was reviewed on pull request #"
              + recorded.reviewed().map(TofuPlanRecorder::pullRequestOf).orElse("")
              + "; apply it through the pull request";
      case HEAD_MOVED ->
          "no plan was reviewed for commit "
              + target.head().substring(0, 7)
              + ", the head of pull request #"
              + pullRequest
              + "; the head moved after the last review";
      case ALREADY_APPLIED -> reviewed + " was already applied";
      case DIFFERS -> "the plan differs from " + reviewed;
      case CLAIMED -> reviewed + " was approved for another CI run; record a new plan to apply it";
    };
  }

  /** Records that the caller's apply applied plan {@code planId}. */
  @POST
  @Path("{planId}/apply")
  @Consumes(MediaType.WILDCARD)
  @Authorize(action = "stack:Lock", loader = TofuWorkspaceEntityLoader.class)
  public Response apply(
      @PathParam("planId") String plan,
      @QueryParam("prior-state-version") String priorStateVersion,
      @QueryParam("commit") String commit,
      @QueryParam("pull-request") Long pullRequest,
      @QueryParam("repository") String repository,
      @QueryParam("vcs-host") String vcsHost,
      @QueryParam("root") String root,
      @QueryParam("run-url") String runUrl,
      @QueryParam("workflow") String workflow,
      @QueryParam("job") String job) {
    StackRef ref = authorized.subject(StackRef.class);
    UUID planId = planId(plan);
    requireValid(commit, pullRequest);
    if (repository != null && !TofuWorkspaceRepository.isRepository(repository)) {
      throw JsonApi.failure(422, "invalid repository", "repository must be owner/name");
    }
    int prior = priorVersion(ref, priorStateVersion);
    TofuPlanRecorder.ApplyLink link =
        recorder.linkApply(
            ref.stackId(),
            currentPrincipal.get().userId(),
            planId,
            prior,
            commit == null ? null : commit.toLowerCase(Locale.ROOT),
            pullRequest,
            ciRuns.fromClient(ref.orgId(), runUrl, workflow, job),
            CiRunLinks.run(runUrl, clientHost(vcsHost)));
    StackUpdate applied =
        link.apply()
            .orElseThrow(
                () ->
                    JsonApi.failure(409, "no apply to record", link.refusal().detail(pullRequest)));
    Optional<String> host = ciRuns.host(ref.orgId(), vcsHost);
    if (repository != null && host.isPresent()) {
      repositories.link(ref.stackId(), host.get(), repository, root);
    }
    ObjectNode resource = JsonApi.resource("applies", applied.id.toString());
    JsonApi.attributes(resource).put("version", applied.version);
    resource.putObject("links").put("console", rules.runConsolePath(ref, applied));
    return JsonApi.document(201, resource);
  }

  private static String clientHost(String vcsHost) {
    return CiRunLinks.clientHost(vcsHost)
        .orElseThrow(
            () -> JsonApi.failure(422, "invalid vcs-host", "vcs-host must be a host name"));
  }

  // The version number of the workspace's state version priorStateVersion, or 0 for none.
  private static int priorVersion(StackRef ref, String priorStateVersion) {
    if ("none".equals(priorStateVersion)) {
      return 0;
    }
    return TofuIds.parseStateVersion(priorStateVersion == null ? "" : priorStateVersion)
        .map(id -> TofuStateVersion.<TofuStateVersion>findById(id))
        .filter(version -> version.stackId.equals(ref.stackId()))
        .map(version -> version.version)
        .orElseThrow(
            () ->
                JsonApi.failure(
                    422,
                    "invalid prior-state-version",
                    "prior-state-version must be a state version of this workspace, or none"));
  }

  private static UUID planId(String plan) {
    try {
      return UUID.fromString(plan == null ? "" : plan);
    } catch (IllegalArgumentException e) {
      throw JsonApi.failure(422, "invalid plan", "plan must be a plan id");
    }
  }

  private static void requireValid(String commit, Long pullRequest) {
    if (commit != null && !COMMIT.matcher(commit).matches()) {
      throw JsonApi.failure(422, "invalid commit", "commit must be a full commit SHA");
    }
    if (pullRequest != null && pullRequest < 1) {
      throw JsonApi.failure(422, "invalid pull-request", "pull-request must be positive");
    }
  }

  // Two uploads of one plan at once: the loser's insert hits the idempotency index and retries.
  private static TofuPlanRecorder.Recorded retryingDuplicate(
      Supplier<TofuPlanRecorder.Recorded> record) {
    try {
      return record.get();
    } catch (PersistenceException e) {
      if (!PersistenceExceptions.isUniqueViolation(e)) {
        throw e;
      }
      return record.get();
    }
  }
}
