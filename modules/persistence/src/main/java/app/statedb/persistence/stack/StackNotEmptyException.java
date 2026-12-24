package app.statedb.persistence.stack;

/** Thrown when a stack or workspace that still manages resources is deleted without force. */
public class StackNotEmptyException extends RuntimeException {

  private final String qualifiedName;
  private final Workspace.Kind kind;

  public StackNotEmptyException(String org, String project, String stack, Workspace.Kind kind) {
    super((kind == Workspace.Kind.tofu ? "workspace" : "stack") + " is not empty");
    this.qualifiedName = org + "/" + project + "/" + stack;
    this.kind = kind;
  }

  public Workspace.Kind kind() {
    return kind;
  }

  public String qualifiedName() {
    return qualifiedName;
  }
}
