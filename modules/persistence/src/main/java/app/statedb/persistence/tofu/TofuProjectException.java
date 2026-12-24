package app.statedb.persistence.tofu;

/** A Terraform project write the project's current state refuses. */
public class TofuProjectException extends RuntimeException {

  public enum Reason {
    NOT_FOUND,
    NAME_TAKEN,
    NOT_EMPTY,
    DEFAULT_PROJECT
  }

  private final Reason reason;

  public TofuProjectException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
