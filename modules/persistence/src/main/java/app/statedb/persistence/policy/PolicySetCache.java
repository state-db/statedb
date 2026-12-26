package app.statedb.persistence.policy;

import app.statedb.persistence.authz.ResourceName;
import com.cedarpolicy.BasicAuthorizationEngine;
import com.cedarpolicy.model.ValidationRequest;
import com.cedarpolicy.model.ValidationResponse;
import com.cedarpolicy.model.entity.Entity;
import com.cedarpolicy.model.policy.LinkValue;
import com.cedarpolicy.model.policy.Policy;
import com.cedarpolicy.model.policy.PolicySet;
import com.cedarpolicy.model.policy.TemplateLink;
import com.cedarpolicy.model.schema.Schema;
import com.cedarpolicy.value.EntityTypeName;
import com.cedarpolicy.value.EntityUID;
import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.Startup;
import io.quarkus.scheduler.Scheduled;
import io.quarkus.scheduler.Scheduled.ConcurrentExecution;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.RollbackException;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.SystemException;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Holds the compiled Cedar policy set. The set is assembled from three sources:
 *
 * <ul>
 *   <li>classpath <b>static policies</b> (the role policies),
 *   <li>classpath <b>templates</b> ({@code StackWriteAccess}, {@code Stack*ResourcePolicy}), and
 *   <li><b>template links</b> built from {@code policy_grants} rows — the per-principal "managed"
 *       grants and per-resource shares.
 * </ul>
 *
 * Built at startup. A transaction that changes grants calls {@link #reloadAfterCommit()} so this
 * pod rebuilds before the request returns; every pod also polls {@link PolicyGrantsGeneration} and
 * rebuilds when it moves, which picks up changes committed elsewhere. Each compiled set carries the
 * generation it was read at, and an older set never replaces a newer one. A failed reload logs and
 * keeps the prior good set so an invalid grant cannot take authorization down.
 */
@Startup
@ApplicationScoped
public class PolicySetCache {

  private static final Logger LOG = Logger.getLogger(PolicySetCache.class);

  private static final EntityTypeName ACTION = type("Action");
  private static final EntityTypeName USER = type("User");
  private static final EntityTypeName ORG = type("Org");
  private static final EntityTypeName STACK = type("Stack");

  private static EntityTypeName type(String name) {
    return EntityTypeName.parse(name).orElseThrow(() -> new IllegalStateException(name + " type"));
  }

  @Inject PolicyStore policyStore;

  private Supplier<Links> links;

  @Inject
  void configureGrants(GrantLinkFinder finder) {
    links = () -> QuarkusTransaction.requiringNew().call(() -> loadLinks(finder));
  }

  private final Object reloadLock = new Object();

  @Inject TransactionSynchronizationRegistry txRegistry;

  @Inject TransactionManager txManager;

  @Inject EntityManager em;

  private record Compiled(PolicySet policySet, long generation) {}

  private record Links(List<TemplateLink> links, long generation) {}

  private volatile Compiled compiled;

  // Action-group membership (e.g. stack:Create ∈ stack:WriteAccess) lives in the schema, but the
  // authorization engine never sees the schema — it resolves `action in Action::"…Access"` against
  // the entity slice. So we derive the action entities (with their memberOf parents) from the
  // schema once at startup and feed them into every request. Schema stays the single source of
  // truth.
  private Set<Entity> actionEntities;

  @PostConstruct
  void load() {
    try {
      Schema schema = new Schema(policyStore.schema());
      actionEntities = deriveActionEntities(schema);
      compiled = build(schema);
    } catch (Exception e) {
      throw new IllegalStateException("failed loading Cedar policies", e);
    }
  }

  /**
   * Rebuilds the policy set from the classpath sources and the current {@code policy_grants} rows.
   * On failure the previous good set is retained.
   */
  public void reload() {
    Compiled next;
    try {
      next = build(new Schema(policyStore.schema()));
    } catch (Exception e) {
      LOG.error("Cedar policy reload failed; keeping previous policy set", e);
      return;
    }
    install(next);
  }

  /** Reloads after commit if the grant generation moved, and never on rollback. */
  public void reloadAfterCommit() {
    int status = txRegistry.getTransactionStatus();
    if (status == Status.STATUS_NO_TRANSACTION) {
      reloadIfStale();
      return;
    }
    if (status != Status.STATUS_ACTIVE || txRegistry.getResource(PolicySetCache.class) != null) {
      return;
    }
    txRegistry.putResource(PolicySetCache.class, Boolean.TRUE);
    try {
      // Not interposed: those run before the pool takes back this transaction's connection.
      txManager
          .getTransaction()
          .registerSynchronization(
              new Synchronization() {
                @Override
                public void beforeCompletion() {}

                @Override
                public void afterCompletion(int completion) {
                  if (completion == Status.STATUS_COMMITTED) {
                    reloadIfStale();
                  }
                }
              });
    } catch (RollbackException e) {
      // Marked rollback-only: there is no commit to follow.
    } catch (SystemException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Picks up grant changes committed by any pod, bounding staleness to the poll interval. */
  @Scheduled(
      every = "{statedb.policy.reload-poll-interval}",
      concurrentExecution = ConcurrentExecution.SKIP)
  public void reloadIfStale() {
    long committed = QuarkusTransaction.requiringNew().call(PolicyGrantsGeneration::current);
    if (committed != compiled.generation()) {
      reload();
    }
  }

  public static PolicySetCache standalone(
      PolicyStore policyStore, Supplier<List<GrantLink>> grants) {
    PolicySetCache cache = new PolicySetCache();
    cache.policyStore = policyStore;
    cache.links = () -> new Links(toLinks(grants.get()), 0);
    cache.load();
    return cache;
  }

  public PolicySet policySet() {
    return compiled.policySet();
  }

  /** The {@code policy_grants_generation} value the installed set was compiled from. */
  public long generation() {
    return compiled.generation();
  }

  // Overlapping reloads may finish out of order; keep whichever read the newer generation.
  private void install(Compiled next) {
    synchronized (reloadLock) {
      if (next.generation() >= compiled.generation()) {
        compiled = next;
      }
    }
  }

  public Set<Entity> actionEntities() {
    return actionEntities;
  }

  private Compiled build(Schema schema) throws Exception {
    Set<Policy> statics = PolicySet.parsePolicies(policyStore.policies()).policies;
    Set<Policy> templates = new HashSet<>();
    for (Map.Entry<String, String> t : policyStore.templates().entrySet()) {
      templates.add(new Policy(t.getValue(), t.getKey()));
    }
    Links links = this.links.get();

    PolicySet assembled = new PolicySet(statics, templates, links.links());
    ValidationResponse response =
        new BasicAuthorizationEngine().validate(new ValidationRequest(schema, assembled));
    if (!response.validationPassed()) {
      throw new IllegalStateException(response.toString());
    }
    assembled.cache();
    return new Compiled(assembled, links.generation());
  }

  private Links loadLinks(GrantLinkFinder finder) {
    // One snapshot for the generation and the rows, so a set is never labeled older than its rows.
    em.createNativeQuery("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ").executeUpdate();
    long generation = PolicyGrantsGeneration.current();
    return new Links(toLinks(finder.all()), generation);
  }

  // One TemplateLink per policy_grants row: ?principal is always the user; ?resource is the stack
  // (org/project/stack, org/-/workspace) for a per-stack share, else the org for a managed
  // (per-org) grant.
  private static List<TemplateLink> toLinks(List<GrantLink> grants) {
    List<TemplateLink> links = new ArrayList<>();
    for (GrantLink g : grants) {
      EntityUID resource =
          g.stackName() != null
              ? STACK.of(
                  ResourceName.stack(
                      g.stackOrg(), g.stackKind().pathProject(g.stackProject()), g.stackName()))
              : ORG.of(ResourceName.org(g.orgName()));
      List<LinkValue> values =
          List.of(
              new LinkValue("?principal", USER.of(g.principalUserId().toString())),
              new LinkValue("?resource", resource));
      links.add(new TemplateLink(g.templateId(), "link:" + g.id(), values));
    }
    return links;
  }

  private static Set<Entity> deriveActionEntities(Schema schema) throws Exception {
    Set<Entity> entities = new HashSet<>();
    JsonNode root = schema.toJsonFormat();
    for (Iterator<JsonNode> namespaces = root.elements(); namespaces.hasNext(); ) {
      JsonNode actions = namespaces.next().get("actions");
      if (actions == null) {
        continue;
      }
      for (Iterator<Map.Entry<String, JsonNode>> it = actions.fields(); it.hasNext(); ) {
        Map.Entry<String, JsonNode> action = it.next();
        Set<EntityUID> parents = new HashSet<>();
        JsonNode memberOf = action.getValue().get("memberOf");
        if (memberOf != null) {
          for (JsonNode parent : memberOf) {
            JsonNode id = parent.get("id");
            if (id == null || !id.isTextual()) {
              throw new IllegalStateException(
                  "action "
                      + action.getKey()
                      + " has invalid memberOf entry in Cedar schema: "
                      + parent);
            }
            parents.add(ACTION.of(id.asText()));
          }
        }
        entities.add(new Entity(ACTION.of(action.getKey()), parents));
      }
    }
    // Copied once here rather than on each actionEntities() call: this is an
    // application-scoped singleton on the authorization path, and every caller
    // only reads the set.
    return Set.copyOf(entities);
  }
}
