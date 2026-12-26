package app.statedb.consoleapi.audit;

import app.statedb.consoleapi.auth.SessionPrincipal;
import app.statedb.persistence.audit.AuditEventFinder;
import app.statedb.persistence.audit.DataAccessFinder;
import app.statedb.persistence.authz.Authorize;
import app.statedb.persistence.authz.SiteEntityLoader;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

/** The audit log across every organization, including site sign-ins, for site administrators. */
@Path("/api/admin/audit")
@SessionPrincipal
@Authorize(action = "audit:ReadSite", loader = SiteEntityLoader.class)
@Produces(MediaType.APPLICATION_JSON)
public class SiteAuditResource {
  @Inject AuditEventFinder finder;
  @Inject DataAccessFinder accessFinder;

  @GET
  public AuditEventsPage list(
      @BeanParam AuditEventsPage.Params params, @QueryParam("org") String org) {
    return AuditEventsPage.of(finder.find(params.filter(null, org), params.cursor));
  }

  @GET
  @Path("access")
  public DataAccessPage access(
      @BeanParam AuditEventsPage.Params params, @QueryParam("org") String org) {
    return DataAccessPage.of(accessFinder.find(params.accessFilter(null, org), params.cursor));
  }
}
