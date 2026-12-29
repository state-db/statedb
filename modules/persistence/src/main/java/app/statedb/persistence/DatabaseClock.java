package app.statedb.persistence;

import io.quarkus.hibernate.orm.panache.Panache;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;

/** Database clock for times compared with ones Postgres stamps, as pod clocks differ. */
public final class DatabaseClock {

  private DatabaseClock() {}

  /** The database's current time; needs an active transaction. */
  public static Instant now() {
    Object value =
        Panache.getEntityManager().createNativeQuery("SELECT clock_timestamp()").getSingleResult();
    return Objects.requireNonNull(toInstant(value));
  }

  /** A native query's timestamp as an {@link Instant}; its Java type varies with Hibernate. */
  public static Instant toInstant(Object value) {
    if (value == null) return null;
    if (value instanceof Instant i) return i;
    if (value instanceof OffsetDateTime o) return o.toInstant();
    if (value instanceof Timestamp t) return t.toInstant();
    throw new IllegalStateException("Unexpected timestamp value: " + value.getClass().getName());
  }
}
