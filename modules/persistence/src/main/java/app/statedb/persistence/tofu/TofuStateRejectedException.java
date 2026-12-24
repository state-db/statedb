package app.statedb.persistence.tofu;

/** A state upload that the workspace's lock or current state does not allow. */
public class TofuStateRejectedException extends RuntimeException {

  public enum Reason {
    NOT_LOCKED,
    CONFLICT,
    /** The upload is malformed: bad MD5, negative serial, or metadata the state contradicts. */
    INVALID
  }

  private final Reason reason;

  public TofuStateRejectedException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
