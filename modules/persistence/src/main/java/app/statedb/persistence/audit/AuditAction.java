package app.statedb.persistence.audit;

/** The management actions recorded in {@code audit_events}, stored by {@link #wire()}. */
public enum AuditAction {
  STATE_IMPORT("state.import"),
  STATE_FORCE_WRITE("state.force_write"),
  /** Reserved for the state rollback operation; nothing records it yet. */
  STATE_ROLLBACK("state.rollback"),
  LOCK_FORCE_UNLOCK("lock.force_unlock"),
  UPDATE_CANCEL("update.cancel"),
  STACK_DELETE("stack.delete"),
  STACK_RENAME("stack.rename"),
  PROJECT_CREATE("project.create"),
  PROJECT_RENAME("project.rename"),
  PROJECT_DELETE("project.delete"),
  WORKSPACE_MOVE("workspace.move"),
  REPOSITORY_SET("workspace.repository_set"),
  REPOSITORY_CLEAR("workspace.repository_clear"),
  TOKEN_CREATE("token.create"),
  TOKEN_REVOKE("token.revoke"),
  MEMBER_ADD("member.add"),
  MEMBER_ROLE_CHANGE("member.role_change"),
  MEMBER_REMOVE("member.remove"),
  ORG_CREATE("org.create"),
  ORG_DELETE("org.delete"),
  LOGIN("auth.login"),
  BREAK_GLASS_LOGIN("auth.break_glass_login");

  private final String wire;

  AuditAction(String wire) {
    this.wire = wire;
  }

  public String wire() {
    return wire;
  }

  public static java.util.Optional<AuditAction> fromWire(String wire) {
    for (AuditAction action : values()) {
      if (action.wire.equals(wire)) {
        return java.util.Optional.of(action);
      }
    }
    return java.util.Optional.empty();
  }
}
