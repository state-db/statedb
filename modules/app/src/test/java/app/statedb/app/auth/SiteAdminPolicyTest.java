package app.statedb.app.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CedarResource;
import app.statedb.persistence.authz.ResourceName;
import app.statedb.persistence.policy.PolicySetCache;
import com.cedarpolicy.BasicAuthorizationEngine;
import com.cedarpolicy.model.AuthorizationRequest;
import com.cedarpolicy.model.Context;
import com.cedarpolicy.model.entity.Entities;
import com.cedarpolicy.model.entity.Entity;
import com.cedarpolicy.model.policy.Policy;
import com.cedarpolicy.model.policy.PolicySet;
import com.cedarpolicy.value.EntityTypeName;
import com.cedarpolicy.value.EntityUID;
import com.cedarpolicy.value.PrimString;
import com.cedarpolicy.value.Value;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@QuarkusTest
class SiteAdminPolicyTest {

  @Inject PolicySetCache policySetCache;
  @Inject Authorizer authorizer;

  @Test
  void siteAdministrationCannotBeDelegatedByAnAdditionalPermit() throws Exception {
    EntityUID admin = uid("User", "admin");
    EntityUID nonAdmin = uid("User", "non-admin");
    EntityUID adminRole = uid("Role", "admin");
    EntityUID action = uid("Action", "provider:Manage");
    EntityUID site = uid("Site", ResourceName.site());

    Set<Policy> policies = new HashSet<>(policySetCache.policySet().policies);
    policies.add(
        new Policy(
            "permit(principal == User::\"non-admin\","
                + " action == Action::\"provider:Manage\","
                + " resource == Site::\""
                + ResourceName.site()
                + "\");",
            "attempted-delegation"));
    PolicySet policySet = new PolicySet(policies, Set.of(), List.of());

    Set<Entity> entities = new HashSet<>(policySetCache.actionEntities());
    entities.add(new Entity(admin, Map.of(), Set.of(adminRole)));
    entities.add(new Entity(nonAdmin));
    entities.add(new Entity(adminRole));
    entities.add(new Entity(site, Map.of("id", new PrimString(ResourceName.site())), Set.of()));

    assertTrue(allowed(admin, action, site, policySet, entities));
    assertFalse(allowed(nonAdmin, action, site, policySet, entities));
  }

  @Test
  void allowListedOidcAndBootstrapSubjectsAreCedarAdmins() {
    AuthenticatedPrincipal admin =
        AuthenticatedPrincipal.consoleSession(UUID.randomUUID(), "https://idp.test", "admin-sub");
    AuthenticatedPrincipal nonAdmin =
        AuthenticatedPrincipal.consoleSession(
            UUID.randomUUID(), "https://idp.test", "someone-else");
    AuthenticatedPrincipal bootstrap =
        AuthenticatedPrincipal.consoleSession(UUID.randomUUID(), "local:bootstrap", "admin");
    // "staging" (not "prod") to avoid the DenyDeleteProtectedStacks guardrail.
    CedarResource stack = stackResource("any-org", "any-proj", "staging");
    CedarResource org = orgResource("any-org");
    CedarResource site = siteResource();

    assertTrue(authorizer.authorize(admin, null, "stack:Delete", stack).allowed());
    assertFalse(authorizer.authorize(nonAdmin, null, "stack:Delete", stack).allowed());
    assertTrue(authorizer.authorize(admin, null, "org:ManageMembers", org).allowed());
    assertFalse(authorizer.authorize(nonAdmin, null, "org:ManageMembers", org).allowed());
    assertTrue(authorizer.authorize(admin, null, "vcs:Manage", org).allowed());
    assertFalse(authorizer.authorize(nonAdmin, null, "vcs:Manage", org).allowed());
    assertTrue(authorizer.authorize(admin, null, "vcs:ManageSite", site).allowed());
    assertFalse(authorizer.authorize(nonAdmin, null, "vcs:ManageSite", site).allowed());
    assertTrue(authorizer.authorize(bootstrap, null, "stack:Delete", stack).allowed());
  }

  private static CedarResource stackResource(String org, String proj, String name) {
    EntityUID o = uid("Org", ResourceName.org(org));
    EntityUID p = uid("Project", ResourceName.project(org, proj));
    EntityUID s = uid("Stack", ResourceName.stack(org, proj, name));
    Set<Entity> entities =
        Set.of(
            new Entity(o, idAttr(ResourceName.org(org)), Set.of()),
            new Entity(p, idAttr(ResourceName.project(org, proj)), Set.of(o)),
            new Entity(s, idAttr(ResourceName.stack(org, proj, name)), Set.of(p)));
    return new CedarResource(s, entities);
  }

  private static CedarResource orgResource(String name) {
    EntityUID uid = uid("Org", ResourceName.org(name));
    return new CedarResource(
        uid, Set.of(new Entity(uid, idAttr(ResourceName.org(name)), Set.of())));
  }

  private static CedarResource siteResource() {
    EntityUID uid = uid("Site", ResourceName.site());
    return new CedarResource(uid, Set.of(new Entity(uid, idAttr(ResourceName.site()), Set.of())));
  }

  private static Map<String, Value> idAttr(String resourceName) {
    return Map.of("id", new PrimString(resourceName));
  }

  private static boolean allowed(
      EntityUID principal,
      EntityUID action,
      EntityUID resource,
      PolicySet policySet,
      Set<Entity> entities)
      throws Exception {
    return new BasicAuthorizationEngine()
        .isAuthorized(
            new AuthorizationRequest(principal, action, resource, new Context()),
            policySet,
            new Entities(entities))
        .success
        .orElseThrow()
        .isAllowed();
  }

  private static EntityUID uid(String type, String id) {
    return EntityTypeName.parse(type).orElseThrow().of(id);
  }
}
