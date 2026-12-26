package app.statedb.app.audit;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;

import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import java.util.List;

/** Committed audit events, read in a transaction of their own. */
public final class AuditEvents {

  private AuditEvents() {}

  public static List<AuditEvent> all() {
    return requiringNew().call(() -> AuditEvent.<AuditEvent>list("order by id"));
  }

  public static List<AuditEvent> of(AuditAction action) {
    return requiringNew()
        .call(() -> AuditEvent.<AuditEvent>list("action = ?1 order by id", action.wire()));
  }

  /** The single event recorded for {@code action}. */
  public static AuditEvent only(AuditAction action) {
    List<AuditEvent> events = of(action);
    if (events.size() != 1) {
      throw new AssertionError("expected one " + action.wire() + " event, found " + events.size());
    }
    return events.getFirst();
  }
}
