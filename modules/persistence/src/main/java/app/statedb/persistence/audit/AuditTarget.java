package app.statedb.persistence.audit;

import app.statedb.persistence.audit.AuditEvent.TargetKind;
import app.statedb.persistence.stack.StackRef;
import java.util.UUID;

/** What an event acted on, and the organization it belongs to. */
public record AuditTarget(TargetKind kind, UUID id, String name, UUID orgId, String orgName) {

  /** A stack as {@code project/stack}. */
  public static AuditTarget stack(StackRef ref) {
    return new AuditTarget(
        TargetKind.stack,
        ref.stackId(),
        ref.projectName() + "/" + ref.stackName(),
        ref.orgId(),
        ref.orgName());
  }

  public static AuditTarget project(UUID orgId, UUID projectId, String name) {
    return new AuditTarget(TargetKind.project, projectId, name, orgId, null);
  }

  public static AuditTarget token(UUID orgId, UUID tokenId, String name) {
    return new AuditTarget(TargetKind.token, tokenId, name, orgId, null);
  }

  public static AuditTarget member(UUID orgId, UUID userId, String name) {
    return new AuditTarget(TargetKind.member, userId, name, orgId, null);
  }

  public static AuditTarget org(UUID orgId, String name) {
    return new AuditTarget(TargetKind.org, orgId, name, orgId, name);
  }

  public static AuditTarget site() {
    return new AuditTarget(TargetKind.site, null, null, null, null);
  }
}
