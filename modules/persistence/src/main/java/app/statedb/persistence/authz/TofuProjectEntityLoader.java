package app.statedb.persistence.authz;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.tofu.TofuIds;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.Optional;

/** Resolves {@code {projectId}} to a Terraform project, authorized on its organization. */
@ApplicationScoped
public class TofuProjectEntityLoader implements EntityLoader<Project> {

  public static final String PROJECT_ID = "projectId";

  @Inject OrgEntityLoader orgs;

  @Override
  public Optional<LoadedResource> load(AuthorizationPath path, AuthenticatedPrincipal principal) {
    return TofuIds.parseProject(path.value(PROJECT_ID))
        .map(id -> Project.<Project>findById(id))
        .filter(p -> p.kind == Workspace.Kind.tofu)
        .flatMap(p -> orgs.load(Organization.findById(p.orgId), principal, p));
  }

  @Override
  public RuntimeException notFound() {
    return new NotFoundException();
  }
}
