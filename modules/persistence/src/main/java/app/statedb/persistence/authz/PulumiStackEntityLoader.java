package app.statedb.persistence.authz;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.stack.StackNotFoundException;
import app.statedb.persistence.stack.StackRef;
import app.statedb.persistence.stack.StackRefResolver;
import app.statedb.persistence.stack.Workspace;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import java.util.Optional;

/** Pulumi-route loader that never resolves a Terraform workspace; not a subclass (isInstance). */
@RequestScoped
public class PulumiStackEntityLoader implements EntityLoader<StackRef> {

  @Inject StackRefResolver resolver;

  @Inject StackReadAuthorizer readAuthorizer;

  private String org;
  private String project;
  private String stack;

  @Override
  public Optional<LoadedResource> load(AuthorizationPath path, AuthenticatedPrincipal principal) {
    org = path.org();
    project = path.project();
    stack = path.stack();
    return resolver
        .resolve(org, project, stack)
        .filter(ref -> ref.kind() == Workspace.Kind.pulumi)
        .flatMap(ref -> readAuthorizer.visibleResource(ref, principal));
  }

  @Override
  public RuntimeException notFound() {
    return new StackNotFoundException(org, project, stack);
  }
}
