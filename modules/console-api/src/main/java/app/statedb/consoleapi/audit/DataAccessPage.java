package app.statedb.consoleapi.audit;

import app.statedb.persistence.audit.DataAccess;
import app.statedb.persistence.audit.DataAccessFinder;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of state and secret access rows as the console reads them. */
public record DataAccessPage(
    List<DataAccessDto> rows, String nextCursor, long total, int pageSize) {

  public record DataAccessDto(
      UUID id,
      Instant bucketStart,
      Instant firstSeenAt,
      Instant lastSeenAt,
      String org,
      String action,
      UUID actorUserId,
      String actorName,
      UUID actorTokenId,
      String actorCredential,
      String targetKind,
      UUID targetId,
      String targetName,
      long requestCount,
      long itemCount,
      List<String> clientIps,
      String lastUserAgent,
      JsonNode detail) {}

  static DataAccessPage of(DataAccessFinder.Page page) {
    return new DataAccessPage(
        page.rows().stream().map(DataAccessPage::dto).toList(),
        page.nextCursor(),
        page.total(),
        DataAccessFinder.PAGE_SIZE);
  }

  private static DataAccessDto dto(DataAccessFinder.Row row) {
    DataAccess access = row.access();
    return new DataAccessDto(
        access.id,
        access.bucketStart,
        access.firstSeenAt,
        access.lastSeenAt,
        access.orgName,
        access.action,
        access.actorUserId,
        row.actorName(),
        access.actorTokenId,
        access.actorCredential,
        access.targetKind.name(),
        access.targetId,
        access.targetName,
        access.requestCount,
        access.itemCount,
        List.copyOf(access.clientIps),
        access.lastUserAgent,
        access.detail);
  }
}
