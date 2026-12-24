package app.statedb.persistence.stack;

/** A restore of an earlier state version that cannot run. */
public class StateRollbackException extends RuntimeException {

  public enum Reason {
    /** The version does not exist or cannot be addressed. */
    NOT_FOUND,
    /** A lock or an update holds the stack; the restore may succeed later. */
    BUSY,
    /** The version cannot become the current state. */
    REFUSED
  }

  private final Reason reason;

  public StateRollbackException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }

  /** A restore reviewed against version {@code expected}, which {@code current} replaced. */
  public static StateRollbackException superseded(int current, int expected) {
    return new StateRollbackException(
        Reason.BUSY,
        "version "
            + current
            + " is the current state, not version "
            + expected
            + "; review the restore again");
  }

  /** Refuses a restore unless the preview's state token matches the current state's. */
  public static void requireReviewed(String expected, String actual, int currentVersion) {
    if (expected.equals(actual)) {
      return;
    }
    String[] reviewed = expected.split(":", 3);
    if (reviewed.length >= 2
        && actual.startsWith(reviewed[0] + ":")
        && reviewed[1].matches("\\d{1,9}")
        && Integer.parseInt(reviewed[1]) != currentVersion) {
      throw superseded(currentVersion, Integer.parseInt(reviewed[1]));
    }
    throw changed();
  }

  /** A restore reviewed against a state that has since changed. */
  public static StateRollbackException changed() {
    return new StateRollbackException(
        Reason.BUSY, "the stack's state changed since the restore was reviewed; review it again");
  }
}
