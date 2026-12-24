package app.statedb.consoleapi.token;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditDetail;
import app.statedb.persistence.audit.AuditLog;
import app.statedb.persistence.audit.AuditTarget;
import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.identity.AdminAllowList;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Path("/api/tokens")
@SessionPrincipal
public class TokensResource {

  @Inject CurrentPrincipal currentPrincipal;

  @Inject AdminAllowList adminAllowList;

  @Inject AuditLog audit;

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  public List<TokenDto> list() {
    AuthenticatedPrincipal caller = currentPrincipal.get();
    List<ApiToken> tokens = ApiToken.list("userId = ?1 order by createdAt desc", caller.userId());
    return tokens.stream().map(TokenDto::from).toList();
  }

  @DELETE
  @Path("/{id}")
  @Transactional
  public Response revoke(@PathParam("id") String rawId) {
    AuthenticatedPrincipal caller = currentPrincipal.get();
    UUID id = parseIdOr404(rawId);
    ApiToken token = ApiToken.findById(id);
    if (token == null
        || (!token.userId.equals(caller.userId())
            && !adminAllowList.isAdmin(caller.iss(), caller.sub()))) {
      throw new NotFoundException();
    }
    audit.record(
        AuditAction.TOKEN_REVOKE,
        AuditTarget.token(token.orgId, token.id, token.description),
        AuditDetail.of("kind", token.kind.name(), "expiresAt", token.expiresAt));
    token.delete();
    return Response.noContent().build();
  }

  private static UUID parseIdOr404(String raw) {
    try {
      return UUID.fromString(raw);
    } catch (IllegalArgumentException e) {
      throw new NotFoundException();
    }
  }

  public record TokenDto(
      UUID id,
      String description,
      ApiToken.Kind kind,
      Instant createdAt,
      Instant expiresAt,
      Instant lastUsedAt) {

    static TokenDto from(ApiToken token) {
      return new TokenDto(
          token.id,
          token.description,
          token.kind,
          token.createdAt,
          token.expiresAt,
          token.lastUsedAt);
    }
  }
}
