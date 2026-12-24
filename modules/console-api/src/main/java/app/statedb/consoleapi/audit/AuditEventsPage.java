package app.statedb.consoleapi.audit;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.audit.AuditAction;
import app.statedb.persistence.audit.AuditEvent;
import app.statedb.persistence.audit.AuditEventFinder;
import app.statedb.persistence.audit.DataAccessAction;
import app.statedb.persistence.audit.DataAccessFinder;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.QueryParam;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One page of audit events as the console reads them. */
public record AuditEventsPage(
    List<AuditEventDto> events, String nextCursor, long total, int pageSize) {

  private static final Set<String> CREDENTIALS =
      Set.of("console_session", "oidc_cli_token", "service_account_token", "break_glass");

  public record AuditEventDto(
      UUID id,
      Instant createdAt,
      String org,
      String action,
      String outcome,
      UUID actorUserId,
      String actorName,
      UUID actorTokenId,
      String actorCredential,
      String targetKind,
      UUID targetId,
      String targetName,
      String clientIp,
      String userAgent,
      JsonNode detail) {}

  /** Query parameters shared by the organization and site views. */
  public static class Params {
    @QueryParam("cursor")
    public String cursor;

    @QueryParam("action")
    public String action;

    @QueryParam("actor")
    public String actor;

    @QueryParam("credential")
    public String credential;

    @QueryParam("targetId")
    public String targetId;

    @QueryParam("target")
    public String target;

    @QueryParam("from")
    public String from;

    @QueryParam("to")
    public String to;

    AuditEventFinder.Filter filter(UUID orgId, String orgName) {
      return new AuditEventFinder.Filter(
          orgId,
          blank(orgName),
          action(blank(action)),
          blank(actor),
          credential(blank(credential)),
          uuid(blank(targetId)),
          blank(target),
          instant("from", blank(from)),
          instant("to", blank(to)));
    }

    DataAccessFinder.Filter accessFilter(UUID orgId, String orgName) {
      return new DataAccessFinder.Filter(
          orgId,
          blank(orgName),
          accessAction(blank(action)),
          blank(actor),
          credential(blank(credential)),
          uuid(blank(targetId)),
          blank(target),
          instant("from", blank(from)),
          instant("to", blank(to)));
    }
  }

  static AuditEventsPage of(AuditEventFinder.Page page) {
    return new AuditEventsPage(
        page.rows().stream().map(AuditEventsPage::dto).toList(),
        page.nextCursor(),
        page.total(),
        AuditEventFinder.PAGE_SIZE);
  }

  private static AuditEventDto dto(AuditEventFinder.Row row) {
    AuditEvent event = row.event();
    return new AuditEventDto(
        event.id,
        event.createdAt,
        event.orgName,
        event.action,
        event.outcome.name(),
        event.actorUserId,
        row.actorName(),
        event.actorTokenId,
        event.actorCredential,
        event.targetKind.name(),
        event.targetId,
        event.targetName,
        event.clientIp,
        event.userAgent,
        event.detail);
  }

  static String blank(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static AuditAction action(String wire) {
    if (wire == null) return null;
    return AuditAction.fromWire(wire)
        .orElseThrow(() -> new RequestValidationException("unknown audit action " + wire));
  }

  private static DataAccessAction accessAction(String wire) {
    if (wire == null) return null;
    return DataAccessAction.fromWire(wire)
        .orElseThrow(() -> new RequestValidationException("unknown access action " + wire));
  }

  private static String credential(String raw) {
    if (raw == null || CREDENTIALS.contains(raw)) return raw;
    throw new RequestValidationException("unknown credential " + raw);
  }

  private static UUID uuid(String raw) {
    if (raw == null) return null;
    try {
      return UUID.fromString(raw);
    } catch (IllegalArgumentException e) {
      throw new RequestValidationException("targetId must be a UUID");
    }
  }

  private static Instant instant(String name, String raw) {
    if (raw == null) return null;
    try {
      return Instant.parse(raw);
    } catch (DateTimeParseException e) {
      throw new RequestValidationException(name + " must be an ISO-8601 instant");
    }
  }
}
