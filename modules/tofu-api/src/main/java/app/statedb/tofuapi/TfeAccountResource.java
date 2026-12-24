package app.statedb.tofuapi;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.auth.AuthenticatedPrincipal.CredentialKind;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.identity.User;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

/** The token's user. {@code terraform login} reads it to check a pasted token. */
@Path("/tfe/api/v2/account/details")
public class TfeAccountResource {

  @Inject CurrentPrincipal currentPrincipal;

  @GET
  public Response details() {
    AuthenticatedPrincipal principal = currentPrincipal.get();
    User user = User.findById(principal.userId());
    if (user == null) {
      throw new NotFoundException();
    }
    ObjectNode node = JsonApi.resource("users", principal.userId().toString());
    ObjectNode attributes = JsonApi.attributes(node);
    attributes.put(
        "username",
        user.displayName == null || user.displayName.isBlank() ? user.sub : user.displayName);
    if (user.email != null) {
      attributes.put("email", user.email);
    }
    attributes.put(
        "is-service-account",
        principal.credential().kind() == CredentialKind.service_account_token);
    return JsonApi.document(node);
  }
}
