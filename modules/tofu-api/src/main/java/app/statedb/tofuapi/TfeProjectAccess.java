package app.statedb.tofuapi;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.authz.AuthorizationDecision;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.authz.OrgEntityLoader;
import app.statedb.persistence.authz.PrincipalRoleResolver;
import app.statedb.persistence.identity.AdminAllowList;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.StackListFinder;
import app.statedb.persistence.stack.StackSummary;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.tofu.TofuIds;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Which Terraform projects and workspaces a caller sees, and the project resource it reads. */
@ApplicationScoped
public class TfeProjectAccess {

  @Inject CurrentPrincipal currentPrincipal;
  @Inject PrincipalRoleResolver roleResolver;
  @Inject StackListFinder stackListFinder;
  @Inject OrgEntityLoader orgs;
  @Inject Authorizer authorizer;
  @Inject AdminAllowList adminAllowList;

  /** Whether the caller is a member of the organization or a site administrator. */
  public boolean isMember(Organization organization) {
    AuthenticatedPrincipal principal = currentPrincipal.get();
    return roleResolver.resolve(principal, organization.id).isPresent()
        || adminAllowList.isAdmin(principal.iss(), principal.sub());
  }

  /** The organization's Terraform workspaces the caller can read and its token reaches. */
  public List<StackSummary> visibleWorkspaces(Organization organization, String project) {
    AuthenticatedPrincipal principal = currentPrincipal.get();
    List<StackSummary> visible =
        principal.credentialScope().singleOrgId().isPresent()
            ? stackListFinder.findVisibleToUserInOrg(
                principal.userId(), organization.id, Workspace.Kind.tofu, project)
            : stackListFinder.findVisibleToUser(
                principal.userId(), organization.name, Workspace.Kind.tofu, project);
    return visible.stream().filter(s -> principal.reaches(s.projectName(), s.stackName())).toList();
  }

  /** A guest sees only projects with a workspace shared with them; a scoped token, its own. */
  public List<Project> visible(Organization organization, List<Project> projects) {
    AuthenticatedPrincipal principal = currentPrincipal.get();
    if (roleResolver.resolve(principal, organization.id).orElse(null) != OrgMember.Role.guest
        && principal.credential().stackScope().mode() == StackScope.Mode.all) {
      return projects;
    }
    Set<String> names =
        visibleWorkspaces(organization, null).stream()
            .map(StackSummary::projectName)
            .collect(Collectors.toSet());
    return projects.stream().filter(p -> names.contains(p.name)).toList();
  }

  /** Creating, renaming and deleting projects needs {@code stack:Create} on the organization. */
  public boolean mayManage(Organization organization, boolean createOnly) {
    AuthenticatedPrincipal principal = currentPrincipal.get();
    if (!createOnly && principal.credential().stackScope().mode() != StackScope.Mode.all) {
      return false;
    }
    return orgs.load(organization, principal, organization)
        .map(r -> authorizer.authorize(principal, r.role(), "stack:Create", r.cedar()))
        .map(AuthorizationDecision::allowed)
        .orElse(false);
  }

  public ObjectNode representation(Project project, Organization organization) {
    ObjectNode node = JsonApi.resource("projects", TofuIds.project(project.id));
    ObjectNode attributes = JsonApi.attributes(node);
    attributes.put("name", project.name);
    boolean manage = mayManage(organization, false);
    ObjectNode permissions = attributes.putObject("permissions");
    permissions.put("can-update", manage);
    permissions.put("can-destroy", manage && !project.isDefault);
    permissions.put("can-create-workspace", mayManage(organization, true));
    JsonApi.relate(node, "organization", "organizations", organization.name);
    return node;
  }
}
