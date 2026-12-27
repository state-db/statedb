package app.statedb.tofuapi;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.AuthorizationDecision;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.LoadedResource;
import app.statedb.persistence.authz.StackReadAuthorizer;
import app.statedb.persistence.events.UpdateEventReader;
import app.statedb.persistence.report.ChangeReportDeriver;
import app.statedb.persistence.report.MarkdownReportRenderer;
import app.statedb.persistence.report.ReportLimits;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.tofu.TofuIds;
import app.statedb.persistence.tofu.TofuStateDocument;
import app.statedb.persistence.tofu.TofuStateUploads;
import app.statedb.persistence.tofu.TofuStateVersion;
import app.statedb.persistence.tofu.TofuStateVersionFinder;
import app.statedb.persistence.tofu.TofuStateWriter;
import app.statedb.persistence.tofu.TofuWorkspaceLock;
import app.statedb.persistence.tofu.TofuWorkspaceRules;
import app.statedb.persistence.update.StackUpdate;
import app.statedb.persistence.vcs.VcsPublicUrl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Renders workspaces, state versions and outputs as the cloud and remote backends read. */
@ApplicationScoped
public class TfeRepresentations {

  static final String API_PATH = "/tfe/api/v2/";

  // Each workspace permission the CLIs read, and the action that grants it.
  private static final Map<String, String> PERMISSIONS =
      Map.of(
          "can-update", "stack:Lock",
          "can-lock", "stack:Lock",
          "can-unlock", "stack:Lock",
          "can-force-unlock", "stack:Unlock",
          "can-read-state-versions", "stack:Read",
          "can-create-state-versions", "stack:Lock",
          "can-destroy", "stack:Delete",
          // Present (even false) tells the CLIs to delete with safe-delete.
          "can-force-delete", "stack:Delete");

  @Inject TofuWorkspaceLock locks;
  @Inject CurrentPrincipal currentPrincipal;
  @Inject StackReadAuthorizer readAuthorizer;
  @Inject Authorizer authorizer;
  @Inject TofuWorkspaceRules rules;
  @Inject UpdateEventReader eventReader;
  @Inject ChangeReportDeriver deriver;
  @Inject MarkdownReportRenderer renderer;
  @Inject VcsPublicUrl publicUrl;

  public ObjectNode workspace(StackRef ref) {
    Stack stack = Stack.findById(ref.stackId());
    Optional<TofuStateVersion.Head> current = TofuStateVersion.currentHead(ref.stackId());

    ObjectNode workspace = JsonApi.resource("workspaces", TofuIds.workspace(ref.stackId()));
    ObjectNode a = JsonApi.attributes(workspace);
    a.put("name", ref.stackName());
    a.put("terraform-version", "latest");
    a.put("locked", locks.isLocked(ref.stackId()));
    a.put("environment", "default");
    TfeWorkspaceSettings.report(a);
    a.put("resource-count", current.map(TofuStateVersion.Head::resourceCount).orElse(0));
    a.putArray("tag-names");
    JsonApi.timestamp(a, "created-at", stack.createdAt);
    JsonApi.timestamp(a, "updated-at", stack.updatedAt);

    ObjectNode permissions = a.putObject("permissions");
    AuthenticatedPrincipal principal = currentPrincipal.get();
    Optional<LoadedResource> resource = readAuthorizer.visibleResource(ref, principal);
    PERMISSIONS.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(
            p ->
                permissions.put(
                    p.getKey(),
                    resource
                        .map(
                            r -> authorizer.authorize(principal, r.role(), p.getValue(), r.cedar()))
                        .map(AuthorizationDecision::allowed)
                        .orElse(false)));
    permissions.put("can-queue-run", false);
    permissions.put("can-queue-apply", false);
    a.putObject("actions").put("is-destroyable", true);
    ObjectNode overwrites = a.putObject("setting-overwrites");
    overwrites.put("execution-mode", false);
    overwrites.put("agent-pool", false);

    JsonApi.relate(workspace, "organization", "organizations", ref.orgName());
    JsonApi.relate(workspace, "project", "projects", TofuIds.project(stack.projectId));
    current.ifPresent(
        v ->
            JsonApi.relate(
                workspace,
                "current-state-version",
                "state-versions",
                TofuIds.stateVersion(v.id())));
    ObjectNode links = workspace.putObject("links");
    links.put("self", API_PATH + "workspaces/" + TofuIds.workspace(ref.stackId()));
    // The tfe provider's html_url.
    links.put("self-html", rules.consolePath(ref));
    return workspace;
  }

  /** The workspace with its current outputs included, as {@code include=outputs} asks. */
  public Response workspaceWithOutputs(StackRef ref) {
    ObjectNode workspace = workspace(ref);
    List<ObjectNode> outputs =
        TofuStateVersion.current(ref.stackId())
            .map(
                version ->
                    version
                        .document()
                        .map(
                            doc ->
                                doc.outputs().values().stream()
                                    .map(o -> workspaceOutput(version, o))
                                    .toList())
                        .orElse(List.<ObjectNode>of()))
            .orElse(List.of());
    JsonApi.relateAll(workspace, "outputs", outputs);
    return JsonApi.document(200, workspace, outputs);
  }

  // Shares the state version output's id, which the tfe provider reads a sensitive value by.
  private ObjectNode workspaceOutput(TofuStateVersion version, TofuStateDocument.Output output) {
    ObjectNode node =
        JsonApi.resource("workspace-outputs", TofuIds.output(version.id, output.name()));
    ObjectNode a = JsonApi.attributes(node);
    a.put("name", output.name());
    a.put("sensitive", output.sensitive());
    a.put("output-type", shapeOf(output.type()));
    if (output.sensitive()) {
      a.putNull("value");
    } else {
      a.set("value", output.value());
    }
    return node;
  }

  /** Whether a comma-separated {@code include} query names {@code name}. */
  static boolean includes(String include, String name) {
    return include != null && Arrays.asList(include.split(",")).contains(name);
  }

  /** Path prefix of the upload URLs, outside the token-authenticated API. */
  static final String UPLOAD_PATH = "/tfe/uploads/";

  /** A state version the CLI announced; it PUTs the state to the upload URLs. */
  public ObjectNode pendingStateVersion(
      StackRef ref,
      TofuStateUploads.Started started,
      TofuStateWriter.Metadata metadata,
      String host) {
    ObjectNode node =
        JsonApi.resource("state-versions", TofuIds.stateVersion(started.stateVersionId()));
    ObjectNode a = JsonApi.attributes(node);
    a.put("serial", metadata.serial());
    a.put("lineage", metadata.lineage());
    a.put("md5", metadata.md5());
    a.put("status", "pending");
    a.put("resources-processed", false);
    // The CLI PUTs to these URLs without its API token, so they must be absolute.
    String base = uploadOrigin(host) + UPLOAD_PATH + started.uploadId() + "/" + started.token();
    a.put("hosted-state-upload-url", base + "/state");
    a.put("hosted-json-state-upload-url", base + "/json");
    JsonApi.relate(node, "workspace", "workspaces", TofuIds.workspace(ref.stackId()));
    return node;
  }

  // HTTPS unless loopback; the host is the request authority, as HTTP/2 has no Host.
  static String uploadOrigin(String host) {
    String h = host == null || host.isBlank() ? "localhost" : host;
    boolean loopback =
        h.equals("localhost")
            || h.startsWith("localhost:")
            || h.startsWith("127.0.0.1")
            || h.startsWith("[::1]");
    return (loopback ? "http://" : "https://") + h;
  }

  public ObjectNode stateVersion(TofuStateVersion version) {
    ObjectNode node =
        finalized(
            version.id,
            version.stackId,
            version.serial,
            version.lineage,
            version.md5,
            version.state.length,
            version.createdAt);
    TofuStateDocument.parse(version.state)
        .ifPresent(doc -> declare(node, 4, doc.terraformVersion()));
    return node;
  }

  /** A listed state version, from the start of its state rather than the whole of it. */
  public ObjectNode stateVersion(UUID stackId, TofuStateVersionFinder.Item item) {
    if (item.pending()) {
      // Upload URLs go only to the caller that announced the version.
      ObjectNode node = JsonApi.resource("state-versions", TofuIds.stateVersion(item.id()));
      ObjectNode a = JsonApi.attributes(node);
      a.put("serial", item.serial());
      a.put("lineage", item.lineage());
      a.put("md5", item.md5());
      a.put("status", "pending");
      a.put("resources-processed", false);
      JsonApi.timestamp(a, "created-at", item.createdAt());
      JsonApi.relate(node, "workspace", "workspaces", TofuIds.workspace(stackId));
      return node;
    }
    ObjectNode node =
        finalized(
            item.id(),
            stackId,
            item.serial(),
            item.lineage(),
            item.md5(),
            item.size(),
            item.createdAt());
    TofuStateDocument.Declared declared = TofuStateDocument.declared(item.prefix());
    if (Integer.valueOf(4).equals(declared.format())) {
      declare(node, 4, declared.terraformVersion());
    }
    return node;
  }

  private static ObjectNode finalized(
      UUID versionId,
      UUID stackId,
      long serial,
      String lineage,
      String md5,
      int size,
      Instant createdAt) {
    String id = TofuIds.stateVersion(versionId);
    ObjectNode node = JsonApi.resource("state-versions", id);
    ObjectNode a = JsonApi.attributes(node);
    a.put("serial", serial);
    a.put("lineage", lineage);
    a.put("md5", md5);
    a.put("size", size);
    a.put("status", "finalized");
    a.put("resources-processed", true);
    a.put("hosted-state-download-url", API_PATH + "state-versions/" + id + "/download");
    JsonApi.timestamp(a, "created-at", createdAt);
    JsonApi.relate(node, "workspace", "workspaces", TofuIds.workspace(stackId));
    return node;
  }

  private static void declare(ObjectNode node, int format, String terraformVersion) {
    ObjectNode a = JsonApi.attributes(node);
    a.put("state-version", format);
    if (terraformVersion != null) {
      a.put("terraform-version", terraformVersion);
    }
  }

  /** Outputs of a state version; sensitive values are only returned by id. */
  public List<ObjectNode> outputs(TofuStateVersion version) {
    return version
        .document()
        .map(
            doc ->
                doc.outputs().values().stream()
                    .map(o -> output(version, o, !o.sensitive()))
                    .toList())
        .orElse(List.of());
  }

  public ObjectNode output(
      TofuStateVersion version, TofuStateDocument.Output output, boolean withValue) {
    ObjectNode node =
        JsonApi.resource("state-version-outputs", TofuIds.output(version.id, output.name()));
    ObjectNode a = JsonApi.attributes(node);
    a.put("name", output.name());
    a.put("sensitive", output.sensitive());
    a.put("type", shapeOf(output.type()));
    if (withValue) {
      a.set("value", output.value());
    } else {
      a.putNull("value");
    }
    if (output.type() != null) {
      a.set("detailed-type", output.type());
    }
    return node;
  }

  // The coarse JSON shape HCP Terraform reports beside the cty type.
  private static String shapeOf(JsonNode type) {
    if (type == null) {
      return "string";
    }
    if (type.isTextual()) {
      return switch (type.asText()) {
        case "number" -> "number";
        case "bool" -> "boolean";
        default -> "string";
      };
    }
    String kind = type.path(0).asText();
    return kind.equals("map") || kind.equals("object") ? "hash" : "array";
  }

  /** The run's report as Markdown, for CI to post when the GitHub App does not. */
  public String report(StackRef ref, StackUpdate update) {
    ReportLimits limits = ReportLimits.defaults();
    UpdateEventReader.EventStream stream = eventReader.stream(ref.stackId(), update.id, 50_000);
    URI link =
        publicUrl.enabled()
            ? publicUrl.resolve(rules.runConsolePath(ref, update).substring(1))
            : null;
    return renderer
        .render(
            deriver
                .derive(ref, update, stream.events(), limits, rules)
                .withTruncated(stream.truncated()),
            link,
            rules.ciRun(ref, update).map(run -> URI.create(run.url())).orElse(null),
            limits)
        .body();
  }
}
