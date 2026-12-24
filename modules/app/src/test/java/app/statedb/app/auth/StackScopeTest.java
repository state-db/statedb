package app.statedb.app.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.auth.StackScope;
import app.statedb.persistence.auth.StackScope.Mode;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class StackScopeTest {

  @Test
  void aBarePatternMatchesTheStackNameInAnyProject() {
    StackScope scope = StackScope.parse(Mode.except, List.of("prod, *-prod"));
    assertFalse(scope.includes("network", "prod"));
    assertFalse(scope.includes("default", "network-prod"));
    assertTrue(scope.includes("network", "dev"));
    assertTrue(scope.includes("prod", "dev"), "a bare pattern never matches the project");
    assertTrue(scope.includes("network", "Prod"), "matching is case-sensitive");
  }

  @Test
  void aQualifiedPatternMatchesProjectAndStack() {
    StackScope scope = StackScope.parse(Mode.only, List.of("payments/*", "*/dev"));
    assertTrue(scope.includes("payments", "prod"));
    assertTrue(scope.includes("network", "dev"));
    assertFalse(scope.includes("network", "prod"));
  }

  @Test
  void aProjectIsIncludedWhenSomeStackInItCouldBe() {
    StackScope only = StackScope.parse(Mode.only, List.of("payments/*", "net-*/dev"));
    assertTrue(only.includesProject("payments"));
    assertTrue(only.includesProject("net-eu"));
    assertFalse(only.includesProject("network"));
    assertTrue(StackScope.parse(Mode.only, List.of("prod")).includesProject("network"));

    StackScope except = StackScope.parse(Mode.except, List.of("payments/*", "net/prod"));
    assertFalse(except.includesProject("payments"));
    assertTrue(except.includesProject("net"));
    assertFalse(StackScope.parse(Mode.except, List.of("*")).includesProject("net"));
    assertTrue(StackScope.ALL.includesProject("net"));
  }

  @Test
  void dotsAndUnderscoresAreLiterals() {
    StackScope scope = StackScope.parse(Mode.only, List.of("a_b.c"));
    assertTrue(scope.includes("p", "a_b.c"));
    assertFalse(scope.includes("p", "aXb.c"));
    assertFalse(scope.includes("p", "a_bxc"));
  }

  @Test
  void theStoredFormRoundTrips() {
    StackScope scope = StackScope.parse(Mode.except, List.of("prod", "prod", "api/prod-*"));
    assertEquals(List.of("prod", "api/prod-*"), scope.patterns());
    assertEquals(scope, StackScope.of(Mode.except, scope.stored()));
    assertEquals(StackScope.ALL, StackScope.of(Mode.all, null));
    assertEquals(null, StackScope.ALL.stored());
  }

  @Test
  void rejectsMalformedScopes() {
    for (List<String> patterns :
        List.of(List.of("a/b/c"), List.of("/prod"), List.of("app/"), List.of("pr?d"))) {
      assertThrows(IllegalArgumentException.class, () -> StackScope.parse(Mode.only, patterns));
    }
    assertThrows(IllegalArgumentException.class, () -> StackScope.parse(Mode.except, List.of()));
    assertThrows(IllegalArgumentException.class, () -> StackScope.parse(Mode.all, List.of("x")));
  }

  @Test
  void manyWildcardsMatchInLinearTime() {
    StackScope scope = StackScope.parse(Mode.only, List.of("*a*a*a*a*a*a*a*a*a*a*b"));
    assertTimeoutPreemptively(
        Duration.ofSeconds(2), () -> assertFalse(scope.includes("p", "a".repeat(40))));
    assertTrue(scope.includes("p", "a".repeat(40) + "b"));
  }

  @Test
  void aNullPatternEntryIsIgnored() {
    assertEquals(
        List.of("prod"), StackScope.parse(Mode.only, Arrays.asList("prod", null)).patterns());
    assertThrows(
        IllegalArgumentException.class,
        () -> StackScope.parse(Mode.only, Collections.singletonList(null)));
  }
}
