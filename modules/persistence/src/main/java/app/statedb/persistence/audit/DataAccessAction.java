package app.statedb.persistence.audit;

import java.util.Optional;

/** The state and secret reads recorded in {@code audit_data_access}, stored by {@link #wire()}. */
public enum DataAccessAction {
  STATE_EXPORT("state.export"),
  STATE_DOWNLOAD("state.download"),
  SECRETS_DECRYPT("secrets.decrypt"),
  OUTPUT_READ_SENSITIVE("output.read_sensitive");

  private final String wire;

  DataAccessAction(String wire) {
    this.wire = wire;
  }

  public String wire() {
    return wire;
  }

  public static Optional<DataAccessAction> fromWire(String wire) {
    for (DataAccessAction action : values()) {
      if (action.wire.equals(wire)) {
        return Optional.of(action);
      }
    }
    return Optional.empty();
  }
}
