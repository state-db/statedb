package app.statedb.app;

import io.quarkus.test.junit.QuarkusTestProfile;
import java.util.Map;

public final class ManagedInstallerProfile implements QuarkusTestProfile {
  @Override
  public Map<String, String> getConfigOverrides() {
    return Map.of(
        "statedb.local-glass.password-hash",
        "$pbkdf2-sha256$600000$c3RhdGVkYi1maXh0dXJlMA==$p/OYbkEBUe4q5qlL9mh8CCCbJJ95ZRGFIiAJlE7qQFo=",
        "statedb.oidc.bootstrap.name",
        "env-provider",
        "statedb.db.rewrite-batched-inserts",
        "false",
        "statedb.compaction.prune.newest-snapshots",
        "2",
        "statedb.compaction.prune.ladder-journal-spacing",
        "3",
        "statedb.compaction.prune.ladder-update-spacing",
        "0",
        "quarkus.arc.exclude-types",
        "app.statedb.persistence.bootstrap.OidcProviderBootstrap");
  }
}
