package app.statedb.persistence;

import io.quarkus.hibernate.orm.panache.Panache;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;

/** Database clock for times compared with ones Postgres stamps, as pod clocks differ. */
public final class DatabaseClock {

  private DatabaseClock() {}

  /** The database's current time; needs an active transaction. */
  public static Instant now() {
    Object value =
        Panache.getEntityManager().createNativeQuery("SELECT clock_timestamp()").getSingleResult();
    if (value instanceof Instant i) return i;
    if (value instanceof OffsetDateTime o) return o.toInstant();
    if (value instanceof Timestamp t) return t.toInstant();
    throw new IllegalStateException("unexpected timestamp type: " + value.getClass());
  }
}
