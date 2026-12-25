package app.statedb.consoleapi.serviceaccount;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.auth.ApiToken.AccessProfile;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.ServiceAccountCreator;
import app.statedb.persistence.identity.ServiceAccountCreator.MintedServiceAccount;
import app.statedb.persistence.identity.ServiceAccountFinder;
import app.statedb.persistence.identity.ServiceAccountRevoker;
import app.statedb.persistence.identity.ServiceAccountView;
import app.statedb.persistence.stack.StackScopeReachFinder;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Console management of an org's CI service accounts. Owner-only (plus platform admins) via the
 * Cedar {@code serviceaccount:*} actions — {@link SessionPrincipal} bridges the session into the
 * same PDP path the Pulumi surface uses. The raw token appears exactly once, in the create
 * response; only its hash is stored.
 */
@Path("/api/orgs/{org}/service-accounts")
@SessionPrincipal
@Produces(MediaType.APPLICATION_JSON)
public class ServiceAccountsResource {

  @Inject ServiceAccountCreator creator;

  @Inject ServiceAccountFinder finder;

  @Inject ServiceAccountRevoker revoker;

  @Inject StackScopeReachFinder reachFinder;

  @Inject AuthorizedResource authorized;

  @Inject CurrentPrincipal currentPrincipal;

  @POST
  @Authorize(action = "serviceaccount:Create", loader = OrgEntityLoader.class)
  @Consumes(MediaType.APPLICATION_JSON)
  public CreatedServiceAccountDto create(CreateRequest body) {
    if (body == null) {
      throw new RequestValidationException("request body is required");
    }
    Organization target = authorized.subject(Organization.class);
    MintedServiceAccount minted =
        creator.create(
            target.id,
            body.name,
            body.expiresInDays,
            body.accessProfile,
            scope(body.stackScope, body.stackPatterns),
            currentPrincipal.get().userId());
    return new CreatedServiceAccountDto(
        minted.accountId(),
        minted.name(),
        minted.rawToken(),
        minted.expiresAt(),
        minted.accessProfile(),
        minted.stackScope().mode(),
        minted.stackScope().patterns());
  }

  /** How many of the organization's stacks a scope reaches, shown before a token is minted. */
  @POST
  @Path("/reach")
  @Authorize(action = "serviceaccount:Create", loader = OrgEntityLoader.class)
  @Consumes(MediaType.APPLICATION_JSON)
  public ReachDto reach(ReachRequest body) {
    Organization target = authorized.subject(Organization.class);
    StackScopeReachFinder.Reach reach =
        reachFinder.reach(
            target.id,
            scope(body == null ? null : body.stackScope, body == null ? null : body.stackPatterns));
    return new ReachDto(reach.reached(), reach.total(), reach.excluded());
  }

  @GET
  @Authorize(action = "serviceaccount:List", loader = OrgEntityLoader.class)
  public List<ServiceAccountDto> list() {
    Organization target = authorized.subject(Organization.class);
    return finder.forOrg(target.id).stream().map(ServiceAccountDto::from).toList();
  }

  @DELETE
  @Path("/{id}")
  @Authorize(action = "serviceaccount:Revoke", loader = OrgEntityLoader.class)
  public Response revoke(@PathParam("id") String id) {
    Organization target = authorized.subject(Organization.class);
    UUID accountId = parseIdOr404(id);
    if (!revoker.revoke(target.id, accountId, currentPrincipal.get().userId())) {
      throw new NotFoundException();
    }
    return Response.noContent().build();
  }

  private static StackScope scope(StackScope.Mode mode, List<String> patterns) {
    try {
      return StackScope.parse(mode, patterns);
    } catch (IllegalArgumentException e) {
      throw new RequestValidationException(e.getMessage());
    }
  }

  // A malformed id is indistinguishable from an unknown one — tenant isolation over diagnostics.
  private static UUID parseIdOr404(String raw) {
    try {
      return UUID.fromString(raw);
    } catch (IllegalArgumentException e) {
      throw new NotFoundException();
    }
  }

  public static class CreateRequest {
    @JsonProperty("name")
    public String name;

    @JsonProperty("expiresInDays")
    public Integer expiresInDays;

    @JsonProperty("accessProfile")
    public AccessProfile accessProfile;

    @JsonProperty("stackScope")
    public StackScope.Mode stackScope;

    @JsonProperty("stackPatterns")
    public List<String> stackPatterns;
  }

  public static class ReachRequest {
    @JsonProperty("stackScope")
    public StackScope.Mode stackScope;

    @JsonProperty("stackPatterns")
    public List<String> stackPatterns;
  }

  public record ReachDto(
      @JsonProperty("reached") int reached,
      @JsonProperty("total") int total,
      @JsonProperty("excluded") List<String> excluded) {}

  /** The one-time create response — the only place the raw token ever appears. */
  public record CreatedServiceAccountDto(
      @JsonProperty("id") UUID id,
      @JsonProperty("name") String name,
      @JsonProperty("token") String token,
      @JsonProperty("expiresAt") Instant expiresAt,
      @JsonProperty("accessProfile") AccessProfile accessProfile,
      @JsonProperty("stackScope") StackScope.Mode stackScope,
      @JsonProperty("stackPatterns") List<String> stackPatterns) {}

  public record ServiceAccountDto(
      @JsonProperty("id") UUID id,
      @JsonProperty("tokenId") UUID tokenId,
      @JsonProperty("name") String name,
      @JsonProperty("accessProfile") AccessProfile accessProfile,
      @JsonProperty("stackScope") StackScope.Mode stackScope,
      @JsonProperty("stackPatterns") List<String> stackPatterns,
      @JsonProperty("org") String org,
      @JsonProperty("orgDisplayName") String orgDisplayName,
      @JsonProperty("createdAt") Instant createdAt,
      @JsonProperty("tokenExpiresAt") Instant tokenExpiresAt,
      @JsonProperty("tokenLastUsedAt") Instant tokenLastUsedAt,
      @JsonProperty("tokenRevokedAt") Instant tokenRevokedAt,
      @JsonProperty("accountDeactivatedAt") Instant accountDeactivatedAt,
      @JsonProperty("createdById") UUID createdById,
      @JsonProperty("createdByName") String createdByName,
      @JsonProperty("createdByEmail") String createdByEmail,
      @JsonProperty("revokedById") UUID revokedById,
      @JsonProperty("revokedByName") String revokedByName,
      @JsonProperty("revokedByEmail") String revokedByEmail) {

    static ServiceAccountDto from(ServiceAccountView v) {
      return new ServiceAccountDto(
          v.id(),
          v.tokenId(),
          v.name(),
          v.accessProfile(),
          v.scope().mode(),
          v.scope().patterns(),
          v.orgName(),
          v.orgDisplayName(),
          v.createdAt(),
          v.tokenExpiresAt(),
          v.tokenLastUsedAt(),
          v.tokenRevokedAt(),
          v.accountDeactivatedAt(),
          v.createdById(),
          v.createdByName(),
          v.createdByEmail(),
          v.revokedById(),
          v.revokedByName(),
          v.revokedByEmail());
    }
  }
}
