package app.statedb.app;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.Map;

public final class NoDefaultProviderProfile implements QuarkusTestProfile {
  @Override
  public Map<String, String> getConfigOverrides() {
    return Map.of(
        "statedb.oidc.default-provider", "",
        "statedb.local-glass.password-hash", "",
        "statedb.compaction.prune.newest-snapshots", "1",
        "statedb.compaction.prune.ladder-journal-spacing", "0",
        "statedb.compaction.prune.ladder-update-spacing", "2");
  }
}
