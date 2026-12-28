package app.statedb.consoleapi.workspace;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.StackEntityLoader;
import app.statedb.persistence.events.StoredEvent;
import app.statedb.persistence.events.UpdateEvent;
import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.report.EventPayloadMasker;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.report.RunChangeDeriver;
import app.statedb.persistence.report.RunChanges;
import app.statedb.persistence.stack.StackDeleter;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.WorkspaceRules;
import app.statedb.persistence.stack.WorkspaceRulesLookup;
import app.statedb.persistence.update.ConsoleUpdateHistoryFinder;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.update.UpdateActorAttributionFinder;
import app.statedb.persistence.vcs.CiRunLinks;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Run details, event logs and the stack delete. The DELETE is here because a class rooted at {@code
 * /api} is never reached for this path.
 */
@Path("/api/pulumi/stacks/{org}/{project}/{stack}")
@SessionPrincipal
@Produces(MediaType.APPLICATION_JSON)
public class ConsoleRunsResource {

  private static final int EVENT_PAGE_SIZE = 500;
  private static final int MAX_CHANGE_EVENTS = 50_000;

  @Inject AuthorizedResource authorized;
  @Inject ConsoleUpdateHistoryFinder finder;
  @Inject UpdateActorAttributionFinder actors;
  @Inject UpdateEventReader eventReader;
  @Inject RunChangeDeriver changeDeriver;
  @Inject WorkspaceRulesLookup workspaceRules;
  @Inject StackDeleter deleter;

  @DELETE
  @Authorize(action = "stack:Delete", loader = StackEntityLoader.class)
  public Response delete() {
    deleter.delete(authorized.subject(StackRef.class), false);
    return Response.noContent().build();
  }

  @GET
  @Path("/updates/{version}")
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public RunResponse update(@PathParam("version") int version) {
    StackRef ref = authorized.subject(StackRef.class);
    return response(
        ref, finder.findUpdate(ref.stackId(), version).orElseThrow(NotFoundException::new));
  }

  @GET
  @Path("/previews/{updateId}")
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public RunResponse preview(@PathParam("updateId") String updateId) {
    StackRef ref = authorized.subject(StackRef.class);
    return response(
        ref,
        finder.findPreview(ref.stackId(), parseUuid(updateId)).orElseThrow(NotFoundException::new));
  }

  @GET
  @Path("/updates/{updateId}/events")
  @Authorize(action = "stack:Read", loader = StackEntityLoader.class)
  public EventsResponse events(
      @PathParam("updateId") String updateId, @QueryParam("after") Integer requestedAfter) {
    StackRef ref = authorized.subject(StackRef.class);
    UUID id = parseUuid(updateId);
    // Scopes the run to this stack: another stack's run must 404 rather than page back empty.
    if (StackUpdate.count("id = ?1 and stackId = ?2", id, ref.stackId()) == 0) {
      throw new NotFoundException();
    }
    int after = requestedAfter == null ? -1 : requestedAfter;
    if (after < -1) throw new BadRequestException("after must be at least -1");
    UpdateEventReader.EventPage page = eventReader.page(ref.stackId(), id, after, EVENT_PAGE_SIZE);
    // A window into a longer stream is masked by paths declared outside it.
    boolean wholeStream = after < 0 && page.events().size() < EVENT_PAGE_SIZE;
    List<StoredEvent> declaring =
        wholeStream
            ? page.events()
            : eventReader.stream(ref.stackId(), id, MAX_CHANGE_EVENTS).events();
    List<EventResponse> rows =
        EventPayloadMasker.mask(
                page.events(), declaring, ReportLimits.defaults().maxSecretScanDepth())
            .stream()
            .map(
                event ->
                    new EventResponse(
                        event.sequence(), event.kind(), event.severity(), event.payload()))
            .toList();
    Integer nextAfter = rows.size() == EVENT_PAGE_SIZE ? rows.getLast().sequence() : null;
    return new EventsResponse(rows, nextAfter);
  }

  private RunResponse response(StackRef ref, StackUpdate update) {
    WorkspaceRules rules = workspaceRules.forStack(ref);
    int maxSecretScanDepth = ReportLimits.defaults().maxSecretScanDepth();
    Optional<RunChanges> fromState = rules.stateChanges(ref, update, maxSecretScanDepth);
    if (fromState.isPresent()) {
      return stateResponse(ref, rules, update, fromState.get());
    }
    JsonNode summary =
        UpdateEvent.<UpdateEvent>find("updateId = ?1 and kind = ?2", update.id, "summary")
            .firstResultOptional()
            .map(event -> event.payload.path("summaryEvent"))
            .orElse(null);
    UpdateEventReader.EventStream stream =
        eventReader.stream(update.stackId, update.id, MAX_CHANGE_EVENTS);
    RunChanges changes =
        changeDeriver.derive(
            stream.events(), maxSecretScanDepth, update.kind == StackUpdate.Kind.REFRESH);
    return new RunResponse(
        update.id,
        update.dryRun ? null : update.version,
        update.kind.wireValue(),
        update.status.wireValue(),
        update.message != null ? update.message : update.description,
        rules.clientLabel(update.runtime),
        update.pulumiVersion,
        update.startedAt,
        update.endedAt,
        summary,
        changes,
        stream.truncated(),
        update.config == null ? Map.of() : update.config,
        update.options == null ? Map.of() : update.options,
        WorkspacesResource.toActorResponse(actors.forUpdates(List.of(update)).get(update.id)),
        rules.runMetadata(update),
        rules.ciRun(ref, update).orElse(null),
        CiRunLinks.githubRepository(update.tags, update.metadata),
        rules.kind().name());
  }

  // A run read from its state has no events, engine summary, configuration, or options.
  private RunResponse stateResponse(
      StackRef ref, WorkspaceRules rules, StackUpdate update, RunChanges changes) {
    return new RunResponse(
        update.id,
        update.version,
        update.kind.wireValue(),
        update.status.wireValue(),
        update.message,
        rules.clientLabel(update.runtime),
        null,
        update.startedAt,
        update.endedAt,
        null,
        changes,
        false,
        Map.of(),
        Map.of(),
        WorkspacesResource.toActorResponse(actors.forUpdates(List.of(update)).get(update.id)),
        rules.runMetadata(update),
        rules.ciRun(ref, update).orElse(null),
        CiRunLinks.githubRepository(update.tags, update.metadata),
        rules.kind().name());
  }

  private static UUID parseUuid(String value) {
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ignored) {
      throw new NotFoundException();
    }
  }

  public record RunResponse(
      UUID id,
      Integer version,
      String kind,
      String status,
      String message,
      String runtime,
      String pulumiVersion,
      Instant startedAt,
      Instant endedAt,
      JsonNode summary,
      RunChanges changes,
      boolean changesTruncated,
      Map<String, Object> config,
      Map<String, Object> options,
      WorkspacesResource.ActorResponse actor,
      Map<String, Object> metadata,
      CiRunLinks.CiRun ciRun,
      String githubRepository,
      String workspaceKind) {}

  public record EventResponse(int sequence, String kind, String severity, JsonNode payload) {}

  /**
   * An empty page always means this run has no more events, never that events were lost. Folding is
   * a representation change and nothing else removes them, so there is no "unavailable" state for
   * the console to distinguish.
   */
  public record EventsResponse(List<EventResponse> events, Integer nextAfter) {}
}
