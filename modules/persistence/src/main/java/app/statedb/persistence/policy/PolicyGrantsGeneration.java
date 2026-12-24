package app.statedb.persistence.policy;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** The single {@code policy_grants_generation} row, advanced by a trigger on every grant change. */
@Entity
@Table(name = "policy_grants_generation")
public class PolicyGrantsGeneration extends PanacheEntityBase {

  @Id
  @Column(name = "singleton", nullable = false, updatable = false)
  public boolean singleton = true;

  @Column(name = "generation", nullable = false, insertable = false, updatable = false)
  public long generation;

  /** The committed generation as seen by the current transaction. */
  public static long current() {
    return PolicyGrantsGeneration.<PolicyGrantsGeneration>findByIdOptional(true)
        .orElseThrow(() -> new IllegalStateException("policy_grants_generation row missing"))
        .generation;
  }
}
