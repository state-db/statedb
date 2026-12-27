package app.statedb.pulumiapi.stack;

import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessLog;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.PulumiStackEntityLoader;
import app.statedb.persistence.stack.AssembledDeployment;
import app.statedb.persistence.stack.StackAssembler;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

@Path("/pulumi/api/stacks/{org}/{project}/{stack}/export")
public class StackExportResource {

  @Inject StackAssembler assembler;

  @Inject AuthorizedResource authorized;

  @Inject DataAccessLog dataAccess;

  @GET
  @Authorize(action = "stack:Read", loader = PulumiStackEntityLoader.class)
  @Produces(MediaType.APPLICATION_JSON)
  public ExportDto export() {
    StackRef ref = authorized.subject(StackRef.class);
    AssembledDeployment assembled = assembler.assemble(ref.stackId());
    dataAccess.record(
        DataAccessAction.STATE_EXPORT,
        AuditTarget.stack(ref),
        0,
        AuditDetail.of("via", "api", "versions", assembled.version()));
    return new ExportDto(assembled.deployment(), assembled.version(), assembled.features());
  }

  /**
   * {@code pulumi stack export --version N}: the CLI appends {@code /N} to the export path.
   * Versions address applied updates (1-based; dry-run rows carry version 0 and never match). An
   * update that has not completed has no {@code end_journal_seq} yet and is not exportable.
   */
  @GET
  @Path("/{version}")
  @Authorize(action = "stack:Read", loader = PulumiStackEntityLoader.class)
  @Produces(MediaType.APPLICATION_JSON)
  public ExportDto exportVersion(@PathParam("version") int version) {
    StackRef ref = authorized.subject(StackRef.class);
    StackUpdate update =
        StackUpdate.<StackUpdate>find(
                "stackId = ?1 and version = ?2 and dryRun = false", ref.stackId(), version)
            .firstResultOptional()
            .orElseThrow(NotFoundException::new);
    if (update.endJournalSeq == null) {
      throw new NotFoundException();
    }
    AssembledDeployment assembled =
        assembler.assembleAt(ref.stackId(), update.endJournalSeq, update.version);
    dataAccess.record(
        DataAccessAction.STATE_EXPORT,
        AuditTarget.stack(ref),
        0,
        AuditDetail.of("via", "api", "versions", version));
    return new ExportDto(assembled.deployment(), assembled.version(), assembled.features());
  }

  public record ExportDto(
      @JsonProperty("deployment") JsonNode deployment,
      @JsonProperty("version") int version,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) @JsonProperty("features")
          List<String> features) {}
}
