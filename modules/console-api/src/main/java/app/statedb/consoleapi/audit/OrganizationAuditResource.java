package app.statedb.consoleapi.audit;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.audit.AuditEventFinder;
import app.statedb.persistence.audit.DataAccessFinder;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.AuthorizedResource;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.identity.Organization;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** The audit log of one organization, for its owners. */
@Path("/api/orgs/{org}/audit")
@SessionPrincipal
@Produces(MediaType.APPLICATION_JSON)
public class OrganizationAuditResource {
  @Inject AuthorizedResource authorized;
  @Inject AuditEventFinder finder;
  @Inject DataAccessFinder accessFinder;

  @GET
  @Authorize(action = "audit:Read", loader = OrgEntityLoader.class)
  public AuditEventsPage list(@BeanParam AuditEventsPage.Params params) {
    Organization org = authorized.subject(Organization.class);
    return AuditEventsPage.of(finder.find(params.filter(org.id, null), params.cursor));
  }

  @GET
  @Path("access")
  @Authorize(action = "audit:Read", loader = OrgEntityLoader.class)
  public DataAccessPage access(@BeanParam AuditEventsPage.Params params) {
    Organization org = authorized.subject(Organization.class);
    return DataAccessPage.of(accessFinder.find(params.accessFilter(org.id, null), params.cursor));
  }
}
