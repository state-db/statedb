package app.statedb.persistence.audit;

import app.statedb.persistence.auth.ApiToken;
import app.statedb.persistence.auth.AuthenticatedPrincipal;
import app.statedb.persistence.authz.CurrentPrincipal;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.stack.StackRefResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.quarkus.arc.Arc;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.transaction.Transactional.TxType;
import java.util.UUID;

/** Records management actions in {@code audit_events}, committing exactly when the action does. */
@ApplicationScoped
public class AuditLog {

  private static final int USER_AGENT_LIMIT = 512;

  @Inject CurrentPrincipal currentPrincipal;
  @Inject Instance<AuditClient> client;
  @Inject StackRefResolver stackRefResolver;

  /** Records a successful action by the request's principal inside the action's transaction. */
  @Transactional(TxType.MANDATORY)
  public void record(AuditAction action, AuditTarget target, JsonNode detail) {
    record(actor(), action, AuditEvent.Outcome.succeeded, target, detail);
  }

  /** Records an action by an explicit actor inside the action's transaction. */
  @Transactional(TxType.MANDATORY)
  public void record(
      AuditActor actor,
      AuditAction action,
      AuditEvent.Outcome outcome,
      AuditTarget target,
      JsonNode detail) {
    insert(actor, action, outcome, target, detail, client());
  }

  /** Records an action inside the action's transaction, for hooks that run outside a request. */
  @Transactional(TxType.MANDATORY)
  public void record(
      AuditActor actor,
      AuditAction action,
      AuditEvent.Outcome outcome,
      AuditTarget target,
      JsonNode detail,
      AuditClient.Info info) {
    insert(actor, action, outcome, target, detail, info);
  }

  /** Records an attempt outside any request transaction, such as a sign-in. */
  @Transactional(TxType.REQUIRES_NEW)
  public void recordAttempt(
      AuditActor actor,
      AuditAction action,
      AuditEvent.Outcome outcome,
      AuditTarget target,
      JsonNode detail,
      AuditClient.Info info) {
    insert(actor, action, outcome, target, detail, info);
  }

  /** The request's principal as an actor. */
  public AuditActor actor() {
    return AuditActor.of(
        Arc.container().requestContext().isActive() ? currentPrincipal.get() : null);
  }

  /** The stack or workspace with this id, named as it is now. */
  public AuditTarget stack(UUID stackId) {
    return stackRefResolver
        .resolveByStackId(stackId)
        .map(AuditTarget::stack)
        .orElseThrow(() -> new IllegalStateException("no stack " + stackId));
  }

  /** The current request's client. */
  public AuditClient.Info client() {
    return client.isResolvable() ? client.get().current() : AuditClient.Info.NONE;
  }

  private static void insert(
      AuditActor actor,
      AuditAction action,
      AuditEvent.Outcome outcome,
      AuditTarget target,
      JsonNode detail,
      AuditClient.Info info) {
    AuditEvent event = new AuditEvent();
    event.orgId = target.orgId();
    event.orgName = target.orgName() != null ? target.orgName() : orgName(target);
    event.action = action.wire();
    event.outcome = outcome;
    event.actorUserId = actor.userId();
    event.actorTokenId = actor.tokenId();
    event.actorCredential = credential(actor);
    event.targetKind = target.kind();
    event.targetId = target.id();
    event.targetName = target.name();
    event.clientIp = info.ip();
    event.userAgent = truncate(info.userAgent());
    event.detail = detail(detail);
    event.persist();
  }

  static JsonNode detail(JsonNode detail) {
    return detail == null ? JsonNodeFactory.instance.objectNode() : detail;
  }

  static String orgName(AuditTarget target) {
    if (target.orgId() == null) {
      return null;
    }
    Organization org = Organization.findById(target.orgId());
    return org == null ? null : org.name;
  }

  static String credential(AuditActor actor) {
    if (actor.credential() != null || actor.tokenId() == null) {
      return actor.credential();
    }
    ApiToken token = ApiToken.findById(actor.tokenId());
    if (token == null) {
      return null;
    }
    return switch (token.kind) {
      case oidc -> AuthenticatedPrincipal.CredentialKind.oidc_cli_token.name();
      case service_account -> AuthenticatedPrincipal.CredentialKind.service_account_token.name();
    };
  }

  static String truncate(String value) {
    return value == null || value.length() <= USER_AGENT_LIMIT
        ? value
        : value.substring(0, USER_AGENT_LIMIT);
  }
}
