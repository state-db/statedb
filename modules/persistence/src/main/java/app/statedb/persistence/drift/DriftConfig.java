package app.statedb.persistence.drift;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;

@ConfigMapping(prefix = "statedb.drift")
public interface DriftConfig {

  /** How long a drift check stands; a stack with no newer check shows its drift as unknown. */
  @WithDefault("7d")
  Duration window();
}
