package app.statedb.persistence.audit;

import app.statedb.persistence.RequestValidationException;
import app.statedb.persistence.identity.User;
import io.quarkus.panache.common.Parameters;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** Reads audit events newest first, one keyset page at a time. */
@ApplicationScoped
public class AuditEventFinder {

  public static final int PAGE_SIZE = 50;

  /** Narrows a read. */
  public record Filter(
      UUID orgId,
      String orgName,
      AuditAction action,
      String actor,
      String credential,
      UUID targetId,
      String target,
      Instant from,
      Instant to) {}

  public record Row(AuditEvent event, String actorName) {}

  public record Page(List<Row> rows, String nextCursor, long total) {}

  public Page find(Filter filter, String cursor) {
    StringBuilder where = new StringBuilder("1 = 1");
    Parameters params = new Parameters();
    if (filter.orgId() != null) {
      where.append(" and orgId = :orgId");
      params.and("orgId", filter.orgId());
    }
    if (filter.orgName() != null) {
      where.append(" and orgName = :orgName");
      params.and("orgName", filter.orgName());
    }
    if (filter.action() != null) {
      where.append(" and action = :action");
      params.and("action", filter.action().wire());
    }
    if (filter.targetId() != null) {
      where.append(" and targetId = :targetId");
      params.and("targetId", filter.targetId());
    }
    if (filter.target() != null) {
      where.append(" and lower(targetName) like :target escape '\\'");
      params.and("target", like(filter.target()));
    }
    if (filter.actor() != null) {
      where.append(ACTOR_MATCH);
      params.and("actor", like(filter.actor()));
    }
    if (filter.credential() != null) {
      where.append(" and actorCredential = :credential");
      params.and("credential", filter.credential());
    }
    if (filter.from() != null) {
      where.append(" and createdAt >= :from");
      params.and("from", filter.from());
    }
    if (filter.to() != null) {
      where.append(" and createdAt < :to");
      params.and("to", filter.to());
    }
    long total = AuditEvent.count(where.toString(), params);

    if (cursor != null) {
      Cursor after = Cursor.decode(cursor);
      where.append(" and (createdAt < :cursorAt or (createdAt = :cursorAt and id < :cursorId))");
      params.and("cursorAt", after.at()).and("cursorId", after.id());
    }
    List<AuditEvent> events =
        AuditEvent.<AuditEvent>find(where.toString(), Sort.descending("createdAt", "id"), params)
            .range(0, PAGE_SIZE)
            .list();
    String next = null;
    if (events.size() > PAGE_SIZE) {
      events = events.subList(0, PAGE_SIZE);
      AuditEvent last = events.getLast();
      next = new Cursor(last.createdAt, last.id).encode();
    }
    Map<UUID, String> names = actorNames(events.stream().map(event -> event.actorUserId).toList());
    List<Row> rows = new ArrayList<>(events.size());
    for (AuditEvent event : events) {
      rows.add(new Row(event, event.actorUserId == null ? null : names.get(event.actorUserId)));
    }
    return new Page(rows, next, total);
  }

  /** Matches actors by email or display name; binds {@code :actor}. */
  static final String ACTOR_MATCH =
      " and actorUserId in (select u.id from User u"
          + " where lower(u.email) like :actor escape '\\'"
          + " or lower(u.displayName) like :actor escape '\\')";

  static Map<UUID, String> actorNames(List<UUID> actorIds) {
    List<UUID> ids = actorIds.stream().filter(Objects::nonNull).distinct().toList();
    if (ids.isEmpty()) {
      return Map.of();
    }
    return User.<User>list("id in ?1", ids).stream()
        .collect(Collectors.toMap(user -> user.id, AuditEventFinder::name));
  }

  private static String name(User user) {
    if (user.email != null) return user.email;
    return user.displayName != null ? user.displayName : user.sub;
  }

  static String like(String text) {
    String escaped =
        text.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    return "%" + escaped + "%";
  }

  /** Position after the last row of a page; opaque to clients. */
  record Cursor(Instant at, UUID id) {
    String encode() {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString((at + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    static Cursor decode(String raw) {
      try {
        String[] parts =
            new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", 2);
        return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
      } catch (IllegalArgumentException | DateTimeParseException | IndexOutOfBoundsException e) {
        throw new RequestValidationException("cursor is invalid");
      }
    }
  }
}
