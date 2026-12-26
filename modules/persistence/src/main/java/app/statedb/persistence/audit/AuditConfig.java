package app.statedb.persistence.audit;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

@ConfigMapping(prefix = "statedb.audit")
public interface AuditConfig {

  /** How long management events are kept before the retention job deletes them. */
  @WithDefault("365d")
  Duration retention();

  /** How long state and secret access rows are kept after their last read. */
  @WithDefault("90d")
  Duration dataAccessRetention();
}
