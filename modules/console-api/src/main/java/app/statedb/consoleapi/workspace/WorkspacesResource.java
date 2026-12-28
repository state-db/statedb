package app.statedb.consoleapi.workspace;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDeniedException;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.StackEntityLoader;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.drift.DriftStatus;
import app.statedb.persistence.drift.DriftStatusFinder;
import app.statedb.persistence.identity.AdminAllowList;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackListFinder;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.stack.StackSummary;
import app.statedb.persistence.stack.StateRollbackException;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceDirectoryFinder;
import app.statedb.persistence.stack.WorkspaceListFinder;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.stack.WorkspaceRulesLookup;
import app.statedb.persistence.stack.WorkspaceSummary;
import app.statedb.persistence.tofu.TofuProjectWriter;
import app.statedb.persistence.tofu.TofuWorkspaceMover;
import app.statedb.persistence.tofu.TofuWorkspaceRepository;
import app.statedb.persistence.update.ConsoleUpdateHistoryFinder;
import app.statedb.persistence.update.RecentUpdatesFinder;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.UpdateActorAttribution;
import app.statedb.persistence.update.UpdateActorAttributionFinder;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Path("/api/workspaces")
@SessionPrincipal
public class WorkspacesResource {

  private static final int PAGE_SIZE = 50;

  @Inject CurrentPrincipal currentPrincipal;

  @Inject AuditLog audit;

  @Inject DataAccessLog dataAccess;

  @Inject WorkspaceListFinder workspaceListFinder;

  @Inject WorkspaceDirectoryFinder workspaceDirectoryFinder;

  @Inject AdminAllowList adminAllowList;

  @Inject StackListFinder stackListFinder;

  @Inject WorkspaceRulesLookup workspaceRules;

  @Inject ConsoleUpdateHistoryFinder updateHistoryFinder;

  @Inject RecentUpdatesFinder recentUpdatesFinder;

  @Inject AuthorizedResource authorized;

  @Inject TofuWorkspaceMover mover;

  @Inject TofuWorkspaceRepository repositories;

  @Inject StackRefResolver stackRefResolver;

  @Inject StackReadAuthorizer readAuthorizer;

  @Inject DriftStatusFinder driftStatusFinder;

  @Inject UpdateActorAttributionFinder actorAttributionFinder;

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  public WorkspaceListResponse list(
      @QueryParam("org") String org,
      @QueryParam("project") String project,
      @QueryParam("kind") String kind,
      @QueryParam("search") String search,
      @QueryParam("status") String status,
      @QueryParam("page") Integer requestedPage) {
    UUID userId = currentPrincipal.get().userId();

    // A project, or a kind alone, lists every match on one page.
    if (project != null || kind != null) {
      List<WorkspaceSummary> summaries =
          workspaceListFinder.findVisibleToUser(userId, org, projectKind(kind), project);
      if (project != null && summaries.isEmpty()) {
        throw new NotFoundException();
      }
      List<WorkspaceResponse> items =
          summaries.stream().map(WorkspacesResource::toResponse).toList();
      return new WorkspaceListResponse(items, 1, items.size(), items.size());
    }

    int page = requestedPage == null ? 1 : Math.max(1, requestedPage);
    String statusFilter = normalizeStatus(status);
    WorkspaceListFinder.PagedWorkspaces paged =
        workspaceListFinder.findVisibleToUserPaged(
            userId, org, search, statusFilter, page, PAGE_SIZE);
    if (org != null && search == null && statusFilter == null && paged.total() == 0) {
      throw new NotFoundException();
    }
    List<WorkspaceResponse> items =
        paged.items().stream().map(WorkspacesResource::toResponse).toList();
    return new WorkspaceListResponse(items, paged.page(), PAGE_SIZE, paged.total());
  }

  /** One Terraform leaf of {@code /directory}, a page at a time. */
  @GET
  @Path("/terraform-leaf")
  @Produces(MediaType.APPLICATION_JSON)
  public WorkspaceListResponse terraformLeaf(
      @QueryParam("org") String org,
      @QueryParam("vcsKind") String vcsKind,
      @QueryParam("vcsOwner") String vcsOwner,
      @QueryParam("vcsRepo") String vcsRepo,
      @QueryParam("vcsRoot") String vcsRoot,
      @QueryParam("status") String status,
      @QueryParam("project") String project,
      @QueryParam("page") Integer requestedPage) {
    if (org == null || ((vcsOwner == null || vcsRepo == null) && project == null)) {
      throw new BadRequestException("org and a repository or project are required");
    }
    WorkspaceListFinder.PagedWorkspaces paged =
        workspaceListFinder.terraformLeafPaged(
            currentPrincipal.get().userId(),
            org,
            vcsKind,
            vcsOwner,
            vcsRepo,
            vcsRoot,
            project,
            normalizeStatus(status),
            requestedPage == null ? 1 : requestedPage,
            PAGE_SIZE);
    List<WorkspaceResponse> items =
        paged.items().stream().map(WorkspacesResource::toResponse).toList();
    return new WorkspaceListResponse(items, paged.page(), PAGE_SIZE, paged.total());
  }

  @GET
  @Path("/summary")
  @Produces(MediaType.APPLICATION_JSON)
  public WorkspaceSummaryResponse summary(@QueryParam("org") String org) {
    WorkspaceListFinder.WorkspaceOverview overview =
        workspaceListFinder.overview(currentPrincipal.get().userId(), org);
    return toSummaryResponse(overview);
  }

  @GET
  @Path("/directory")
  @Produces(MediaType.APPLICATION_JSON)
  public WorkspaceDirectoryResponse directory(@QueryParam("org") String org) {
    AuthenticatedPrincipal caller = currentPrincipal.get();
    UUID userId = caller.userId();
    WorkspaceDirectoryFinder.DirectoryResult result = workspaceDirectoryFinder.find(userId, org);
    boolean membershipRequired = false;
    if (org != null
        && result.projects().isEmpty()
        && !workspaceDirectoryFinder.isOrganizationVisible(userId, org)) {
      // Only a site admin learns that an organization exists without being a member.
      if (!adminAllowList.isAdmin(caller.iss(), caller.sub())
          || Organization.count("name", org) == 0) {
        throw new NotFoundException();
      }
      membershipRequired = true;
    }
    List<ProjectDirectoryResponse> projects =
        result.projects().stream()
            .map(
                p ->
                    new ProjectDirectoryResponse(
                        p.org(),
                        p.project(),
                        p.kind(),
                        p.projectCreatedAt(),
                        p.vcsKind(),
                        p.vcsOwner(),
                        p.vcsRepo(),
                        p.vcsRoot(),
                        p.stackCount(),
                        p.resourceCount(),
                        p.unknownCount(),
                        p.runningCount(),
                        p.failedCount(),
                        p.driftedCount(),
                        p.lastActivityAt(),
                        p.hcpProjects(),
                        p.workspaceNames()))
            .toList();
    return new WorkspaceDirectoryResponse(
        toSummaryResponse(result.overview()), projects, membershipRequired);
  }

  @GET
  @Path("/updates/recent")
  @Produces(MediaType.APPLICATION_JSON)
  public RecentUpdatesResponse recentUpdates(
      @QueryParam("org") String org,
      @QueryParam("includePreviews") boolean includePreviews,
      @QueryParam("status") String status,
      @QueryParam("limit") Integer requestedLimit) {
    String statusFilter = normalizeStatus(status);
    int limit = requestedLimit == null ? 25 : Math.max(1, Math.min(requestedLimit, 50));
    RecentUpdatesFinder.RecentUpdatesResult result =
        recentUpdatesFinder.find(
            currentPrincipal.get().userId(), org, includePreviews, statusFilter, limit);
    return new RecentUpdatesResponse(
        result.running().stream().map(WorkspacesResource::toRecentUpdateRow).toList(),
        result.recent().stream().map(WorkspacesResource::toRecentUpdateRow).toList());
  }

  private static WorkspaceSummaryResponse toSummaryResponse(
      WorkspaceListFinder.WorkspaceOverview overview) {
    return new WorkspaceSummaryResponse(
        overview.stacks(),
        overview.projects(),
        overview.resources(),
        overview.failed(),
        overview.running(),
        overview.drifted());
  }

  private static RecentUpdateRow toRecentUpdateRow(RecentUpdatesFinder.RecentUpdateItem item) {
    return new RecentUpdateRow(
        item.id(),
        item.org(),
        item.project(),
        item.stack(),
        item.workspaceKind(),
        item.version(),
        item.dryRun(),
        item.kind(),
        item.status(),
        item.message(),
        item.summary(),
        toActorResponse(item.actor()),
        item.startedAt(),
        item.endedAt(),
        item.prNumber(),
        item.githubRepository());
  }

  // A project belongs to one kind, so a project filter also names its kind; Pulumi is the default.
  private static Workspace.Kind projectKind(String kind) {
    if (kind == null || kind.isBlank()) {
      return Workspace.Kind.pulumi;
    }
    try {
      return Workspace.Kind.valueOf(kind);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException("invalid kind");
    }
  }

  private static String normalizeStatus(String status) {
    if (status == null || status.isBlank() || "all".equals(status)) {
      return null;
    }
    if (!status.equals("running") && !status.equals("failed") && !status.equals("drifted")) {
      throw new BadRequestException("invalid status");
    }
    return status;
  }

  @GET
  @Path("/{org}/{project}/{stack}")
  @Produces(MediaType.APPLICATION_JSON)
  public StackDetailResponse get(
      @PathParam("org") String org,
      @PathParam("project") String project,
      @PathParam("stack") String stack) {
    WorkspaceSummary summary = workspaceListFinder.detailsFor(visibleStack(org, project, stack));
    WorkspaceRules.CurrentState current =
        workspaceRules
            .forKind(summary.workspaceKind())
            .currentState(summary.stackId(), summary.stackName());
    JsonNode resources = current.resources();
    Stack stackEntity = Stack.findById(summary.stackId());
    StackState state = StackState.find("stackId", summary.stackId()).singleResult();
    return new StackDetailResponse(
        summary.stackId(),
        stackEntity.workspaceId,
        stackEntity.createdAt,
        summary.orgName(),
        summary.projectName(),
        summary.stackName(),
        summary.version(),
        summary.resourceCount(),
        summary.lastUpdate() == null
            ? null
            : new LastUpdateResponse(
                summary.lastUpdate().id(),
                summary.lastUpdate().kind(),
                summary.lastUpdate().status(),
                summary.lastUpdate().startedAt(),
                summary.lastUpdate().version(),
                toActorResponse(summary.lastUpdate().actor()),
                summary.lastUpdate().githubRepository(),
                summary.lastUpdate().source()),
        summary.lock() == null
            ? null
            : new LockResponse(
                summary.lock().id(), summary.lock().lockedBy(), summary.lock().lockedAt()),
        summary.workspaceKind().name(),
        resources.isArray() ? resources : JsonNodeFactory.instance.arrayNode(),
        current.toolVersion(),
        stackEntity.tags == null ? Map.of() : stackEntity.tags,
        state.baseSnapshotVersion,
        state.journalEntriesSinceCompaction,
        stackRefResolver
            .resolveByStackId(summary.stackId())
            .map(ref -> readAuthorizer.permits(ref, currentPrincipal.get(), "stack:Rename"))
            .orElse(false),
        current.exportable(),
        toDriftResponse(summary.drift()));
  }

  /** The stack's drift and what its latest check found. */
  @GET
  @Path("/{org}/{project}/{stack}/drift")
  @Produces(MediaType.APPLICATION_JSON)
  public DriftDetailResponse drift(
      @PathParam("org") String org,
      @PathParam("project") String project,
      @PathParam("stack") String stack) {
    StackSummary summary = visibleStack(org, project, stack);
    DriftStatusFinder.DriftDetails details = driftStatusFinder.details(summary.stackId());
    return new DriftDetailResponse(
        toDriftResponse(details.status()),
        details.window().toSeconds(),
        details.changes().changed().stream()
            .map(
                r ->
                    new DriftedResourceResponse(
                        r.urn(),
                        r.name(),
                        r.type(),
                        r.op(),
                        r.stateful(),
                        r.properties().stream()
                            .filter(p -> !p.internal())
                            .map(RunChanges.PropertyChange::path)
                            .toList()))
            .toList(),
        details.changes().outputs().stream()
            .map(o -> new DriftedOutputResponse(o.key(), o.kind()))
            .toList(),
        details.truncated());
  }

  private static DriftResponse toDriftResponse(DriftStatus drift) {
    return new DriftResponse(
        drift.state().wireValue(),
        drift.resources(),
        drift.outputs(),
        drift.checkedAt(),
        drift.checkId(),
        drift.checkVersion());
  }

  /** Moves a Terraform workspace to another Terraform project of its organization. */
  @PUT
  @Path("/{org}/{project}/{stack}/project")
  @Consumes(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Rename", loader = StackEntityLoader.class)
  public Response move(MoveRequest body) {
    StackRef ref = terraformWorkspace();
    if (body == null || body.project() == null) {
      throw new BadRequestException("project is required");
    }
    Project target =
        TofuProjectWriter.findByName(ref.orgId(), body.project())
            .orElseThrow(() -> new BadRequestException("no Terraform project " + body.project()));
    mover.move(ref, target);
    return Response.noContent().build();
  }

  /** Sets a workspace's repository and directory, or clears them when blank. */
  @PUT
  @Path("/{org}/{project}/{stack}/repository")
  @Consumes(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Rename", loader = StackEntityLoader.class)
  public Response repository(RepositoryRequest body) {
    StackRef ref = terraformWorkspace();
    String repository = body == null || body.repository() == null ? "" : body.repository().trim();
    if (repository.isEmpty()) {
      repositories.unlink(ref.stackId());
    } else if (!TofuWorkspaceRepository.isRepository(repository)) {
      throw new BadRequestException("repository must be owner/name");
    } else {
      repositories.link(ref.stackId(), null, repository, body.directory());
    }
    return Response.noContent().build();
  }

  private StackRef terraformWorkspace() {
    StackRef ref = authorized.subject(StackRef.class);
    if (ref.kind() != Workspace.Kind.tofu) {
      throw new BadRequestException("only a Terraform workspace has this setting");
    }
    return ref;
  }

  @GET
  @Path("/{org}/{project}/{stack}/export")
  @Produces(MediaType.APPLICATION_JSON)
  public ExportResponse export(
      @PathParam("org") String org,
      @PathParam("project") String project,
      @PathParam("stack") String stack) {
    StackSummary summary = visibleStack(org, project, stack);
    ExportResponse export =
        workspaceRules
            .forKind(summary.workspaceKind())
            .export(summary.stackId())
            .map(state -> new ExportResponse(state.version(), state.deployment()))
            .orElseThrow(() -> new NotFoundException("the workspace has no state"));
    dataAccess.record(
        DataAccessAction.STATE_EXPORT,
        audit.stack(summary.stackId()),
        0,
        AuditDetail.of("via", "console", "versions", export.version()));
    return export;
  }

  /** The stack's state versions, newest first, and whether the caller may restore one. */
  @GET
  @Path("/{org}/{project}/{stack}/state-versions")
  @Produces(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public StateHistoryResponse stateVersions(@QueryParam("page") Integer requestedPage) {
    StackRef ref = authorized.subject(StackRef.class);
    int page = requestedPage == null ? 1 : requestedPage;
    if (page < 1) {
      throw new BadRequestException("page must be positive");
    }
    WorkspaceRules.StateHistory history =
        workspaceRules.forStack(ref).stateHistory(ref.stackId(), page, PAGE_SIZE);
    List<UUID> updateIds =
        history.versions().stream().map(WorkspaceRules.HistoryEntry::updateId).toList();
    List<StackUpdate> updates =
        updateIds.isEmpty() ? List.of() : StackUpdate.list("id in ?1", updateIds);
    Map<UUID, UpdateActorAttribution> actors = actorAttributionFinder.forUpdates(updates);
    List<StateVersionRow> rows =
        history.versions().stream()
            .map(
                v ->
                    new StateVersionRow(
                        v.version(),
                        v.serial(),
                        v.createdAt(),
                        v.updateId(),
                        v.resourceCount(),
                        v.restoredFrom(),
                        v.downloadable(),
                        toActorResponse(actors.get(v.updateId()))))
            .toList();
    return new StateHistoryResponse(rows, page, PAGE_SIZE, history.total(), canRestore(ref));
  }

  /** State version {@code version} as the console downloads it, with secrets masked. */
  @GET
  @Path("/{org}/{project}/{stack}/state-versions/{version}/download")
  @Produces(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public ExportResponse downloadVersion(@PathParam("version") int version) {
    StackRef ref = authorized.subject(StackRef.class);
    WorkspaceRules.StateExport export =
        workspaceRules
            .forStack(ref)
            .export(ref.stackId(), version)
            .orElseThrow(() -> new NotFoundException("the version has no state"));
    ObjectNode detail = AuditDetail.of("via", "console", "versions", version);
    if (export.serial() != null) {
      detail.put("serials", export.serial());
    }
    dataAccess.record(DataAccessAction.STATE_DOWNLOAD, audit.stack(ref.stackId()), 0, detail);
    return new ExportResponse(export.version(), export.deployment());
  }

  /** What restoring {@code version} would change, and why it would be refused. */
  @GET
  @Path("/{org}/{project}/{stack}/state-versions/{version}/restore-preview")
  @Produces(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public RestorePreviewResponse restorePreview(@PathParam("version") int version) {
    StackRef ref = authorized.subject(StackRef.class);
    WorkspaceRules.RestorePreview preview =
        rollback(() -> workspaceRules.forStack(ref).restorePreview(ref, version));
    return new RestorePreviewResponse(
        preview.added(),
        preview.removed(),
        preview.changed(),
        preview.refusal(),
        preview.currentVersion(),
        preview.currentState());
  }

  /** Restores {@code version} as a new current version. */
  @POST
  @Path("/{org}/{project}/{stack}/state-versions/{version}/restore")
  @Produces(MediaType.APPLICATION_JSON)
  @Authorize(action = "stack:Rollback", loader = StackEntityLoader.class)
  public RestoreResponse restore(
      @PathParam("version") int version, @QueryParam("current") String current) {
    StackRef ref = authorized.subject(StackRef.class);
    if (!readAuthorizer.permits(ref, currentPrincipal.get(), "stack:Lock")) {
      throw new AuthorizationDeniedException("stack:Lock");
    }
    if (current == null || current.isBlank()) {
      throw new BadRequestException("current must name the state the restore was reviewed against");
    }
    UUID userId = currentPrincipal.get().userId();
    return new RestoreResponse(
        rollback(() -> workspaceRules.forStack(ref).restore(ref, userId, version, current)));
  }

  private boolean canRestore(StackRef ref) {
    return readAuthorizer.permits(ref, currentPrincipal.get(), "stack:Rollback")
        && readAuthorizer.permits(ref, currentPrincipal.get(), "stack:Lock");
  }

  private static <T> T rollback(Supplier<T> action) {
    try {
      return action.get();
    } catch (StateRollbackException e) {
      int status =
          switch (e.reason()) {
            case NOT_FOUND -> 404;
            case BUSY -> 409;
            case REFUSED -> 422;
          };
      throw new WebApplicationException(
          Response.status(status).entity(Map.of("error", e.getMessage())).build());
    }
  }

  @GET
  @Path("/{org}/{project}/{stack}/updates")
  @Produces(MediaType.APPLICATION_JSON)
  public UpdateHistoryResponse updates(
      @PathParam("org") String org,
      @PathParam("project") String project,
      @PathParam("stack") String stack,
      @QueryParam("page") Integer requestedPage,
      @QueryParam("kind") String requestedKind,
      @QueryParam("status") String requestedStatus) {
    StackSummary workspace = visibleStack(org, project, stack);
    int page = requestedPage == null ? 1 : requestedPage;
    if (page < 1) {
      throw new BadRequestException("page must be positive");
    }
    StackUpdate.Kind kind = parseEnum(StackUpdate.Kind.class, requestedKind, "kind");
    StackUpdate.Status status = parseEnum(StackUpdate.Status.class, requestedStatus, "status");
    int pageSize = 50;
    var history = updateHistoryFinder.find(workspace.stackId(), kind, status, page, pageSize);
    List<UpdateHistoryRow> rows =
        history.updates().stream()
            .map(
                update ->
                    new UpdateHistoryRow(
                        update.id,
                        update.dryRun ? null : update.version,
                        update.kind.wireValue(),
                        update.status.wireValue(),
                        update.message != null ? update.message : update.description,
                        history.summaries().get(update.id),
                        toActorResponse(history.actors().get(update.id)),
                        CiRunLinks.githubRepository(update.tags, update.metadata),
                        CiRunLinks.source(update.metadata),
                        update.startedAt,
                        update.endedAt))
            .toList();
    return new UpdateHistoryResponse(rows, page, pageSize, history.total());
  }

  private static <E extends Enum<E>> E parseEnum(
      Class<E> type, String value, String parameterName) {
    if (value == null || value.isBlank()) return null;
    try {
      return Enum.valueOf(type, value.replace('-', '_').toUpperCase());
    } catch (IllegalArgumentException ignored) {
      throw new BadRequestException("invalid " + parameterName);
    }
  }

  private StackSummary visibleStack(String org, String project, String stack) {
    UUID userId = currentPrincipal.get().userId();
    return stackListFinder
        .findVisibleToUser(userId, org, project, stack)
        .orElseThrow(NotFoundException::new);
  }

  private static WorkspaceResponse toResponse(WorkspaceSummary summary) {
    return new WorkspaceResponse(
        summary.stackId(),
        summary.workspaceKind().name(),
        summary.orgName(),
        summary.projectName(),
        summary.projectCreatedAt(),
        summary.stackName(),
        summary.version(),
        summary.resourceCount(),
        summary.lastUpdate() == null
            ? null
            : new LastUpdateResponse(
                summary.lastUpdate().id(),
                summary.lastUpdate().kind(),
                summary.lastUpdate().status(),
                summary.lastUpdate().startedAt(),
                summary.lastUpdate().version(),
                toActorResponse(summary.lastUpdate().actor()),
                summary.lastUpdate().githubRepository(),
                summary.lastUpdate().source()),
        summary.lock() == null
            ? null
            : new LockResponse(
                summary.lock().id(), summary.lock().lockedBy(), summary.lock().lockedAt()),
        summary.failed(),
        toDriftResponse(summary.drift()));
  }

  static ActorResponse toActorResponse(UpdateActorAttribution actor) {
    return actor == null
        ? null
        : new ActorResponse(
            actor.kind(),
            actor.principalId(),
            actor.credentialId(),
            actor.displayName(),
            actor.email(),
            actor.fallback(),
            actor.accessProfile(),
            actor.revoked());
  }

  public record WorkspaceResponse(
      UUID id,
      String kind,
      String org,
      String project,
      Instant projectCreatedAt,
      String stack,
      int version,
      Long resourceCount,
      LastUpdateResponse lastUpdate,
      LockResponse lock,
      boolean failed,
      DriftResponse drift) {}

  /** A stack's drift; {@code unknown} when no check has run within the window. */
  public record DriftResponse(
      String status,
      int resources,
      int outputs,
      Instant checkedAt,
      UUID checkId,
      Integer checkVersion) {}

  public record DriftDetailResponse(
      DriftResponse drift,
      long windowSeconds,
      List<DriftedResourceResponse> resources,
      List<DriftedOutputResponse> outputs,
      boolean truncated) {}

  /** A resource changed outside the tool, with the paths that changed. */
  public record DriftedResourceResponse(
      String urn, String name, String type, String op, boolean stateful, List<String> paths) {}

  public record DriftedOutputResponse(String name, String kind) {}

  public record LastUpdateResponse(
      UUID id,
      String kind,
      String status,
      Instant startedAt,
      Integer version,
      ActorResponse actor,
      String githubRepository,
      Map<String, String> source) {}

  public record ActorResponse(
      String kind,
      UUID principalId,
      UUID credentialId,
      String displayName,
      String email,
      String fallback,
      String accessProfile,
      boolean revoked) {}

  public record LockResponse(UUID lockId, String lockedBy, Instant lockedAt) {}

  public record MoveRequest(@JsonProperty("project") String project) {}

  public record RepositoryRequest(
      @JsonProperty("repository") String repository, @JsonProperty("directory") String directory) {}

  public record StackDetailResponse(
      UUID id,
      UUID workspaceId,
      Instant createdAt,
      String org,
      String project,
      String name,
      int version,
      Long resourceCount,
      LastUpdateResponse lastUpdate,
      LockResponse lock,
      String kind,
      JsonNode resources,
      /** The Pulumi CLI version, or the CLI and version that wrote a tofu workspace's state. */
      String pulumiVersion,
      Map<String, String> tags,
      int baseSnapshotVersion,
      int journalEntriesSinceCompaction,
      /** Whether the caller may move the workspace or set its repository. */
      boolean canRename,
      /** Whether the console can export the current state. */
      boolean stateExportable,
      DriftResponse drift) {}

  public record ExportResponse(int version, JsonNode deployment) {}

  public record StateVersionRow(
      int version,
      Long serial,
      Instant createdAt,
      UUID updateId,
      Integer resourceCount,
      Integer restoredFrom,
      boolean downloadable,
      ActorResponse actor) {}

  public record StateHistoryResponse(
      List<StateVersionRow> versions, int page, int pageSize, long total, boolean canRestore) {}

  public record RestoreResponse(int version) {}

  /** Resources the restore adds, removes and changes against {@code currentVersion}. */
  public record RestorePreviewResponse(
      int added,
      int removed,
      int changed,
      String refusal,
      int currentVersion,
      String currentState) {}

  public record UpdateHistoryResponse(
      List<UpdateHistoryRow> updates, int page, int pageSize, long total) {}

  public record WorkspaceListResponse(
      List<WorkspaceResponse> items, int page, int pageSize, long total) {}

  public record WorkspaceSummaryResponse(
      long stacks, long projects, long resources, long failed, long running, long drifted) {}

  public record ProjectDirectoryResponse(
      String org,
      String project,
      String kind,
      Instant projectCreatedAt,
      String vcsKind,
      String vcsOwner,
      String vcsRepo,
      String vcsRoot,
      long stackCount,
      long resourceCount,
      long unknownCount,
      long runningCount,
      long failedCount,
      long driftedCount,
      Instant lastActivityAt,
      List<String> hcpProjects,
      List<String> workspaceNames) {}

  public record WorkspaceDirectoryResponse(
      WorkspaceSummaryResponse overview,
      List<ProjectDirectoryResponse> projects,
      boolean membershipRequired) {}

  public record RecentUpdateRow(
      UUID id,
      String org,
      String project,
      String stack,
      String workspaceKind,
      Integer version,
      boolean dryRun,
      String kind,
      String status,
      String message,
      JsonNode summary,
      ActorResponse actor,
      Instant startedAt,
      Instant endedAt,
      Long prNumber,
      String githubRepository) {}

  public record RecentUpdatesResponse(
      List<RecentUpdateRow> running, List<RecentUpdateRow> recent) {}

  public record UpdateHistoryRow(
      UUID id,
      Integer version,
      String kind,
      String status,
      String message,
      JsonNode summary,
      ActorResponse actor,
      String githubRepository,
      Map<String, String> source,
      Instant startedAt,
      Instant endedAt) {}
}
