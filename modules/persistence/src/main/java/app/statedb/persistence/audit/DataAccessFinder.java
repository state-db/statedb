package app.statedb.persistence.audit;

import io.quarkus.panache.common.Parameters;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads data access rows newest bucket first, one keyset page at a time. */
@ApplicationScoped
public class DataAccessFinder {

  public static final int PAGE_SIZE = AuditEventFinder.PAGE_SIZE;

  /** Narrows a read. */
  public record Filter(
      UUID orgId,
      String orgName,
      DataAccessAction action,
      String actor,
      String credential,
      UUID targetId,
      String target,
      Instant from,
      Instant to) {}

  public record Row(DataAccess access, String actorName) {}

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
      params.and("target", AuditEventFinder.like(filter.target()));
    }
    if (filter.actor() != null) {
      where.append(AuditEventFinder.ACTOR_MATCH);
      params.and("actor", AuditEventFinder.like(filter.actor()));
    }
    if (filter.credential() != null) {
      where.append(" and actorCredential = :credential");
      params.and("credential", filter.credential());
    }
    if (filter.from() != null) {
      where.append(" and bucketStart > :from");
      params.and("from", filter.from().minus(DataAccessLog.BUCKET));
    }
    if (filter.to() != null) {
      where.append(" and bucketStart < :to");
      params.and("to", filter.to());
    }
    long total = DataAccess.count(where.toString(), params);

    if (cursor != null) {
      AuditEventFinder.Cursor after = AuditEventFinder.Cursor.decode(cursor);
      where.append(
          " and (bucketStart < :cursorAt or (bucketStart = :cursorAt and id < :cursorId))");
      params.and("cursorAt", after.at()).and("cursorId", after.id());
    }
    List<DataAccess> rows =
        DataAccess.<DataAccess>find(where.toString(), Sort.descending("bucketStart", "id"), params)
            .range(0, PAGE_SIZE)
            .list();
    String next = null;
    if (rows.size() > PAGE_SIZE) {
      rows = rows.subList(0, PAGE_SIZE);
      DataAccess last = rows.getLast();
      next = new AuditEventFinder.Cursor(last.bucketStart, last.id).encode();
    }
    Map<UUID, String> names =
        AuditEventFinder.actorNames(rows.stream().map(row -> row.actorUserId).toList());
    List<Row> out = new ArrayList<>(rows.size());
    for (DataAccess row : rows) {
      out.add(new Row(row, names.get(row.actorUserId)));
    }
    return new Page(out, next, total);
  }
}
