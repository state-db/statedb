package app.statedb.persistence.policy;

import io.quarkus.arc.Arc;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;

/** Reloads the local Cedar policy set after a transaction that writes a {@link PolicyGrant}. */
public class PolicyGrantListener {

  @PostPersist
  @PostUpdate
  @PostRemove
  void changed(PolicyGrant grant) {
    Arc.container().instance(PolicySetCache.class).get().reloadAfterCommit();
  }
}
