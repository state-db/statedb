package app.statedb.persistence.stack;

import app.statedb.persistence.auth.StackScope;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Counts the stacks and workspaces in an organization that a token's stack scope reaches. */
@ApplicationScoped
public class StackScopeReachFinder {

  static final int EXAMPLES = 5;

  /** {@code excluded} names up to {@value #EXAMPLES} stacks the scope leaves out. */
  public record Reach(int reached, int total, List<String> excluded) {}

  public Reach reach(UUID orgId, StackScope scope) {
    List<Stack> stacks =
        Stack.<Stack>find(
                "from Stack s join fetch s.project p where s.orgId = ?1 order by p.name, s.name",
                orgId)
            .list();
    int reached = 0;
    List<String> excluded = new ArrayList<>();
    for (Stack stack : stacks) {
      if (scope.includes(stack.project.name, stack.name)) {
        reached++;
      } else if (excluded.size() < EXAMPLES) {
        excluded.add(stack.project.name + "/" + stack.name);
      }
    }
    return new Reach(reached, stacks.size(), excluded);
  }
}
