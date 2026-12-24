package app.statedb.persistence.stack;

import app.statedb.persistence.PersistenceIds;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.util.UUID;

@ApplicationScoped
public class CompactionJobEnqueuer {

  @Inject EntityManager em;

  public void enqueue(UUID stackId) {
    // Postgres upsert against the partial unique active-job index coalesces bursts per stack.
    // Terraform workspaces have no journal, so they are never compacted.
    em.createNativeQuery(
            """
            INSERT INTO compaction_jobs (id, stack_id, status)
            SELECT ?1, s.id, 'pending'
              FROM stacks s
             WHERE s.id = ?2 AND s.kind = 'pulumi'
            ON CONFLICT (stack_id) WHERE status IN ('pending', 'running') DO NOTHING
            """)
        .setParameter(1, PersistenceIds.newId())
        .setParameter(2, stackId)
        .executeUpdate();
  }
}
