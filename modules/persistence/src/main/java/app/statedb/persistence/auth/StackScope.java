package app.statedb.persistence.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The stacks a service-account token reaches in its organization, chosen when it is minted. */
public record StackScope(Mode mode, List<String> patterns) {

  public static final StackScope ALL = new StackScope(Mode.all, List.of());

  private static final Pattern SEGMENT = Pattern.compile("^[A-Za-z0-9._*-]{1,100}$");

  public enum Mode {
    all,
    except,
    only
  }

  public StackScope {
    patterns = List.copyOf(patterns);
    if ((mode == Mode.all) != patterns.isEmpty()) {
      throw new IllegalArgumentException(
          mode == Mode.all
              ? "a token that reaches all stacks takes no patterns"
              : "list at least one stack pattern");
    }
    patterns.forEach(StackScope::validate);
  }

  /** Rebuilds the scope stored on a token; {@code stored} is the comma-joined pattern list. */
  public static StackScope of(Mode mode, String stored) {
    if (mode == null || mode == Mode.all) {
      return ALL;
    }
    return new StackScope(mode, stored == null ? List.of() : List.of(stored.split(",")));
  }

  /** Parses patterns as an operator types them: comma- or whitespace-separated. */
  public static StackScope parse(Mode mode, List<String> input) {
    List<String> patterns = new ArrayList<>();
    for (String entry : input == null ? List.<String>of() : input) {
      if (entry == null) {
        continue;
      }
      for (String part : entry.split("[,\\s]+")) {
        if (!part.isEmpty() && !patterns.contains(part)) {
          patterns.add(part);
        }
      }
    }
    return new StackScope(mode == null ? Mode.all : mode, patterns);
  }

  /** The comma-joined pattern list stored on the token, or null for {@link Mode#all}. */
  public String stored() {
    return mode == Mode.all ? null : String.join(",", patterns);
  }

  public boolean includes(String project, String stack) {
    return switch (mode) {
      case all -> true;
      case except -> !matchesAny(project, stack);
      case only -> matchesAny(project, stack);
    };
  }

  /** Whether the scope includes some stack that could exist in the project. */
  public boolean includesProject(String project) {
    return switch (mode) {
      case all -> true;
      case except -> patterns.stream().noneMatch(p -> coversProject(p, project));
      case only ->
          patterns.stream().anyMatch(p -> p.indexOf('/') < 0 || projectMatches(p, project));
    };
  }

  // A pattern whose stack segment is only '*' matches every stack in the projects it names.
  private static boolean coversProject(String pattern, String project) {
    String stack = pattern.substring(pattern.indexOf('/') + 1);
    return stack.chars().allMatch(c -> c == '*')
        && (pattern.indexOf('/') < 0 || projectMatches(pattern, project));
  }

  private static boolean projectMatches(String pattern, String project) {
    return glob(pattern.substring(0, pattern.indexOf('/')), project);
  }

  private boolean matchesAny(String project, String stack) {
    for (String pattern : patterns) {
      int slash = pattern.indexOf('/');
      boolean match =
          slash < 0
              ? glob(pattern, stack)
              : glob(pattern.substring(0, slash), project)
                  && glob(pattern.substring(slash + 1), stack);
      if (match) {
        return true;
      }
    }
    return false;
  }

  // Iterative matching: a regex built from repeated '*' backtracks exponentially on a miss.
  private static boolean glob(String pattern, String name) {
    if (name == null) {
      return false;
    }
    int p = 0;
    int n = 0;
    int star = -1;
    int mark = 0;
    while (n < name.length()) {
      if (p < pattern.length() && pattern.charAt(p) == '*') {
        star = p++;
        mark = n;
      } else if (p < pattern.length() && pattern.charAt(p) == name.charAt(n)) {
        p++;
        n++;
      } else if (star >= 0) {
        p = star + 1;
        n = ++mark;
      } else {
        return false;
      }
    }
    while (p < pattern.length() && pattern.charAt(p) == '*') {
      p++;
    }
    return p == pattern.length();
  }

  private static void validate(String pattern) {
    String[] segments = pattern.split("/", -1);
    if (segments.length > 2) {
      throw new IllegalArgumentException(
          "stack pattern " + pattern + " has more than one /; use stack or project/stack");
    }
    for (String segment : segments) {
      if (!SEGMENT.matcher(segment).matches()) {
        throw new IllegalArgumentException(
            "stack pattern "
                + pattern
                + " may use only letters, digits, '.', '_', '-', and '*' around one /");
      }
    }
  }
}
