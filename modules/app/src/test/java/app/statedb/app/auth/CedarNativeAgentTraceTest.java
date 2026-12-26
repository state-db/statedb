package app.statedb.app.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.Authorizer;
import app.statedb.persistence.authz.CedarResource;
import app.statedb.persistence.authz.ResourceName;
import app.statedb.persistence.identity.AdminAllowList;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.policy.ClasspathPolicyStore;
import app.statedb.persistence.policy.GrantLink;
import app.statedb.persistence.policy.PolicySetCache;
import app.statedb.persistence.stack.Workspace;
import com.cedarpolicy.BasicAuthorizationEngine;
import com.cedarpolicy.model.AuthorizationRequest;
import com.cedarpolicy.model.Context;
import com.cedarpolicy.model.entity.Entities;
import com.cedarpolicy.model.entity.Entity;
import com.cedarpolicy.model.policy.PolicySet;
import com.cedarpolicy.value.EntityTypeName;
import com.cedarpolicy.value.EntityUID;
import com.cedarpolicy.value.PrimString;
import com.cedarpolicy.value.Value;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Exercises every production Cedar call path ({@link ClasspathPolicyStore}, {@link PolicySetCache}
 * policy/template parsing, schema validation, caching, and {@link Authorizer} evaluation) without
 * booting Quarkus, so {@code native-agent-trace} traces Cedar reachability directly.
 */
class CedarNativeAgentTraceTest {

  @Test
  void exercisesAllCedarPolicyLoadingValidationAndAuthorizationPaths() throws Exception {
    UUID sharedUserId = UUID.randomUUID();
    UUID orgGrantUserId = UUID.randomUUID();
    List<GrantLink> grants =
        List.of(
            new GrantLink(
                UUID.randomUUID(),
                "StackReadResourcePolicy",
                sharedUserId,
                "acme",
                "acme",
                "proj",
                "staging",
                Workspace.Kind.pulumi),
            new GrantLink(
                UUID.randomUUID(),
                "StackWriteAccess",
                orgGrantUserId,
                "acme",
                null,
                null,
                null,
                null));

    AtomicReference<List<GrantLink>> currentGrants = new AtomicReference<>(List.of());
    PolicySetCache cache =
        PolicySetCache.standalone(new ClasspathPolicyStore(), currentGrants::get);
    Authorizer authorizer =
        Authorizer.standalone(cache, new AdminAllowList(Optional.of("https://idp.test:admin-sub")));

    CedarResource staging = stackResource("acme", "proj", "staging");
    CedarResource prod = stackResource("acme", "proj", "prod");
    AuthenticatedPrincipal owner =
        AuthenticatedPrincipal.consoleSession(UUID.randomUUID(), "https://idp.test", "owner-sub");
    AuthenticatedPrincipal guest =
        AuthenticatedPrincipal.consoleSession(sharedUserId, "https://idp.test", "guest-sub");
    AuthenticatedPrincipal admin =
        AuthenticatedPrincipal.consoleSession(UUID.randomUUID(), "https://idp.test", "admin-sub");
    AuthenticatedPrincipal service =
        new AuthenticatedPrincipal(
            UUID.randomUUID(),
            "local:test",
            "svc",
            UUID.randomUUID(),
            "acme",
            OrgMember.Role.service,
            ApiToken.Kind.service_account,
            UUID.randomUUID(),
            ApiToken.AccessProfile.stack_lifecycle);

    // Verify reload() swaps in updated grants rather than silently retaining the initial set.
    assertFalse(authorizer.authorize(guest, OrgMember.Role.guest, "stack:Read", staging).allowed());
    currentGrants.set(grants);
    cache.reload();

    // Cached PolicySet path (StatefulAuthRequest).
    assertTrue(authorizer.authorize(owner, OrgMember.Role.owner, "stack:Read", staging).allowed());
    assertTrue(authorizer.authorize(guest, OrgMember.Role.guest, "stack:Read", staging).allowed());
    assertFalse(
        authorizer.authorize(guest, OrgMember.Role.guest, "stack:Delete", staging).allowed());
    assertTrue(authorizer.authorize(admin, null, "stack:Delete", staging).allowed());
    assertFalse(authorizer.authorize(admin, null, "stack:Delete", prod).allowed());
    assertTrue(
        authorizer.authorize(service, OrgMember.Role.service, "stack:Create", staging).allowed());

    // Uncached PolicySet path (BasicAuthorizationEngine$AuthorizationRequest).
    PolicySet uncached = new PolicySet(cache.policySet().policies, Set.of(), List.of());
    EntityUID userUid = uid("User", "uncached-owner");
    EntityUID ownerRole = uid("Role", "owner");
    Set<Entity> entities = new HashSet<>(cache.actionEntities());
    entities.addAll(staging.entities());
    entities.add(new Entity(ownerRole));
    entities.add(new Entity(userUid, Map.of(), Set.of(ownerRole)));
    assertTrue(
        new BasicAuthorizationEngine()
            .isAuthorized(
                new AuthorizationRequest(
                    userUid, uid("Action", "stack:Read"), staging.resourceUid(), new Context()),
                uncached,
                new Entities(entities))
            .success
            .orElseThrow()
            .isAllowed());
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

  private static EntityUID uid(String type, String id) {
    return EntityTypeName.parse(type).orElseThrow().of(id);
  }

  private static Map<String, Value> idAttr(String resourceName) {
    return Map.of("id", new PrimString(resourceName));
  }
}
