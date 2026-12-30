package app.statedb.app.console;

import static app.statedb.app.console.LocalGlassTestSupport.COOKIE;
import static app.statedb.app.console.LocalGlassTestSupport.PASSWORD;
import static app.statedb.app.console.LocalGlassTestSupport.login;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.identity.OrgMember;
import app.statedb.persistence.identity.Organization;
import app.statedb.persistence.identity.User;
import app.statedb.persistence.lock.StackLock;
import app.statedb.persistence.policy.PolicyGrant;
import app.statedb.persistence.stack.Project;
import app.statedb.persistence.stack.Snapshot;
import app.statedb.persistence.stack.Stack;
import app.statedb.persistence.stack.StackState;
import app.statedb.persistence.stack.StackTagWriter;
import app.statedb.persistence.stack.Workspace;
import app.statedb.persistence.stack.WorkspaceDirectoryFinder;
import app.statedb.persistence.stack.WorkspaceListFinder;
import app.statedb.persistence.update.RecentUpdatesFinder;
import app.statedb.persistence.update.StackUpdate;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@QuarkusTest
class WorkspaceDirectoryAndRecentUpdatesTest extends DatabaseTest {

  @Inject WorkspaceDirectoryFinder directoryFinder;
  @Inject StackTagWriter tagWriter;
  @Inject WorkspaceListFinder workspaceListFinder;
  @Inject RecentUpdatesFinder recentUpdatesFinder;

  @Test
  @TestTransaction
  void directoryAggregatesProjectsByVcsRepoAndFolderAndRespectsVisibility() {
    Organization visible = org("dir-visible", "Dir Visible");
    Organization hidden = org("dir-hidden", "Dir Hidden");
    User member = user("dir-member");
    membership(visible, member, OrgMember.Role.member);

    Stack vpcProd =
        stack(
            visible,
            "vpc-core",
            "prod",
            Stack.VISIBILITY_INTERNAL,
            Map.of(
                "vcs:kind", "github.com",
                "vcs:owner", "acme",
                "vcs:repo", "platform-infra",
                "vcs:root", "./infra/network/"));
    Stack vpcDev = stack(visible, "vpc-core", "dev", Stack.VISIBILITY_INTERNAL, Map.of());
    Stack rootProj =
        stack(
            visible,
            "warehouse",
            "prod",
            Stack.VISIBILITY_INTERNAL,
            Map.of(
                "vcs:kind", "github.com",
                "vcs:owner", "acme",
                "vcs:repo", "data-warehouse",
                "vcs:root", "."));
    Stack standalone =
        stack(
            visible,
            "sandbox",
            "local",
            Stack.VISIBILITY_INTERNAL,
            Map.of("gitHub:owner", "legacy", "gitHub:repo", "sandbox"));
    Stack privateHidden = stack(visible, "secret-proj", "prod", Stack.VISIBILITY_PRIVATE, Map.of());
    Stack privateShared = stack(visible, "shared-proj", "prod", Stack.VISIBILITY_PRIVATE, Map.of());
    grantRead(visible, member, privateShared);
    stack(hidden, "other-proj", "prod", Stack.VISIBILITY_INTERNAL, Map.of());

    snapshotResources(vpcProd, 12);
    snapshotResources(vpcDev, 5);
    snapshotResources(rootProj, 8);
    snapshotResources(privateHidden, 99);
    snapshotResources(privateShared, 3);

    update(
        vpcProd,
        StackUpdate.Kind.UPDATE,
        StackUpdate.Status.IN_PROGRESS,
        false,
        2,
        Instant.parse("2026-08-01T12:00:00Z"),
        member,
        null);
    update(
        rootProj,
        StackUpdate.Kind.UPDATE,
        StackUpdate.Status.FAILED,
        false,
        4,
        Instant.parse("2026-08-01T11:00:00Z"),
        member,
        null);
    // Failed preview does not mark the stack/project as failed
    update(
        vpcDev,
        StackUpdate.Kind.UPDATE,
        StackUpdate.Status.SUCCEEDED,
        false,
        1,
        Instant.parse("2026-08-01T10:00:00Z"),
        member,
        null);
    update(
        vpcDev,
        StackUpdate.Kind.PREVIEW,
        StackUpdate.Status.FAILED,
        true,
        0,
        Instant.parse("2026-08-01T11:30:00Z"),
        member,
        null);
    update(
        privateShared,
        StackUpdate.Kind.PREVIEW,
        StackUpdate.Status.FAILED,
        true,
        0,
        Instant.parse("2026-08-01T11:45:00Z"),
        member,
        null);
    lock(standalone, "local-cli", Instant.parse("2026-08-01T12:05:00Z"));
    em.flush();
    em.clear();

    WorkspaceDirectoryFinder.DirectoryResult result = directoryFinder.find(member.id, null);

    assertEquals(4, result.overview().projects());
    assertEquals(5, result.overview().stacks());
    assertEquals(28, result.overview().resources());
    assertEquals(2, result.overview().running());
    assertEquals(1, result.overview().failed());

    List<WorkspaceDirectoryFinder.ProjectDirectoryEntry> entries = result.projects();
    assertEquals(4, entries.size());

    // Ordered by vcs_owner, vcs_repo, vcs_root NULLS FIRST, then standalone (NULLS LAST)
    var warehouse = entries.get(0);
    assertEquals("warehouse", warehouse.project());
    assertEquals("github.com", warehouse.vcsKind());
    assertEquals("acme", warehouse.vcsOwner());
    assertEquals("data-warehouse", warehouse.vcsRepo());
    assertNull(warehouse.vcsRoot());
    assertEquals(1, warehouse.failedCount());

    var vpc = entries.get(1);
    assertEquals("vpc-core", vpc.project());
    assertEquals("github.com", vpc.vcsKind());
    assertEquals("acme", vpc.vcsOwner());
    assertEquals("platform-infra", vpc.vcsRepo());
    assertEquals("infra/network", vpc.vcsRoot());
    assertEquals(2, vpc.stackCount());
    assertEquals(17, vpc.resourceCount());
    assertEquals(1, vpc.runningCount());

    var sandbox = entries.get(2);
    assertEquals("sandbox", sandbox.project());
    assertNull(sandbox.vcsOwner());
    assertNull(sandbox.vcsRepo());
    assertEquals(1, sandbox.runningCount());

    var shared = entries.get(3);
    assertEquals("shared-proj", shared.project());
    assertEquals(3, shared.resourceCount());

    assertTrue(directoryFinder.isOrganizationVisible(member.id, "dir-visible"));
    assertFalse(directoryFinder.isOrganizationVisible(member.id, "dir-hidden"));
  }

  @Test
  @TestTransaction
  void directoryUsesLatestCompleteRepositoryAmongVisiblePulumiStacks() {
    Organization org = org("migration", "Migration");
    User member = user("reader");
    membership(org, member, OrgMember.Role.member);
    Stack old =
        stack(
            org,
            "network",
            "old",
            Stack.VISIBILITY_INTERNAL,
            Map.of("vcs:owner", "old", "vcs:repo", "legacy"));
    Stack prod =
        stack(
            org,
            "network",
            "prod",
            Stack.VISIBILITY_INTERNAL,
            Map.of(
                "vcs:kind", "github.com",
                "vcs:owner", "old",
                "vcs:repo", "legacy",
                "vcs:root", "wrong"));
    Stack dev = stack(org, "network", "dev", Stack.VISIBILITY_INTERNAL, Map.of("vcs:root", "dev"));
    Stack hidden =
        stack(
            org,
            "network",
            "hidden",
            Stack.VISIBILITY_PRIVATE,
            Map.of("vcs:owner", "private", "vcs:repo", "hidden"));

    Instant time = Instant.ofEpochSecond(Instant.now().getEpochSecond() + 60);
    stateVersion(old, member, 1, time, Map.of("vcs:owner", "old", "vcs:repo", "legacy"));
    stateVersion(
        prod,
        member,
        1,
        time.plusSeconds(1),
        Map.of(
            "vcs:kind", "bitbucket.org",
            "vcs:owner", "acme",
            "vcs:repo", "infra",
            "vcs:root", "network"));
    stateVersion(
        dev,
        member,
        1,
        time.plusSeconds(2),
        Map.of("vcs:owner", "partial", "gitHub:repo", "other"));
    stateVersion(hidden, member, 1, time.plusSeconds(3), Map.of("vcs:owner", "x", "vcs:repo", "y"));
    preview(old, member, time.plusSeconds(5), Map.of("vcs:owner", "fork", "vcs:repo", "infra"));
    em.flush();
    em.clear();

    var result = directoryFinder.find(member.id, org.name);
    assertEquals(1, result.projects().size());
    var project = result.projects().getFirst();
    assertEquals(3, project.stackCount());
    assertEquals("bitbucket.org", project.vcsKind());
    assertEquals("acme", project.vcsOwner());
    assertEquals("infra", project.vcsRepo());
    assertEquals("network", project.vcsRoot());
    assertEquals(time.plusSeconds(5), project.lastActivityAt());
  }

  @Test
  @TestTransaction
  void directoryFallsBackToStackTagsWhenLatestStateLacksARepository() {
    Organization org = org("edits", "Edits");
    User member = user("editor");
    membership(org, member, OrgMember.Role.member);
    Stack stack =
        stack(
            org,
            "network",
            "prod",
            Stack.VISIBILITY_INTERNAL,
            Map.of("vcs:owner", "old", "vcs:repo", "legacy", "vcs:root", "original"));
    Instant time = Instant.now().minusSeconds(60);
    stateVersion(stack, member, 1, time, Map.of("vcs:owner", "acme", "vcs:repo", "infra"));
    em.flush();
    var checkout = directoryFinder.find(member.id, org.name).projects().getFirst();
    assertEquals("infra", checkout.vcsRepo());
    assertNull(checkout.vcsRoot());

    stateVersion(stack, member, 2, time.plusSeconds(1), Map.of("vcs:root", "wrong"));
    em.flush();
    var fallback = directoryFinder.find(member.id, org.name).projects().getFirst();
    assertEquals("old", fallback.vcsOwner());
    assertEquals("legacy", fallback.vcsRepo());
    assertEquals("original", fallback.vcsRoot());

    stateVersion(stack, member, 3, time.plusSeconds(2), null);
    em.flush();
    assertEquals(
        "legacy", directoryFinder.find(member.id, org.name).projects().getFirst().vcsRepo());
  }

  @Test
  @TestTransaction
  void directoryRanksFallbackTagsByStackTimeAndStateTagsByUpdateTime() {
    Organization org = org("repo-time", "Repository Time");
    User member = user("repo-editor");
    membership(org, member, OrgMember.Role.member);
    Stack imported = stack(org, "app", "stage", Stack.VISIBILITY_INTERNAL, Map.of());
    Stack prod = stack(org, "app", "prod", Stack.VISIBILITY_INTERNAL, Map.of());
    Instant time = Instant.now().minusSeconds(60);
    stateVersion(imported, member, 1, time, null);
    stateVersion(prod, member, 1, time.plusSeconds(10), repository("deployed"));
    tagWriter.replaceTags(imported.id, Map.of("vcs:owner", "acme", "vcs:repo", "manual"));
    em.flush();
    assertEquals(
        "manual", directoryFinder.find(member.id, org.name).projects().getFirst().vcsRepo());

    // A subsequent tagless state must not give the manual tags a newer timestamp.
    Instant edit = imported.updatedAt;
    stateVersion(prod, member, 2, edit.plusSeconds(10), repository("current"));
    stateVersion(imported, member, 2, edit.plusSeconds(20), Map.of("vcs:root", "other"));
    em.flush();
    assertEquals(
        "current", directoryFinder.find(member.id, org.name).projects().getFirst().vcsRepo());
  }

  @Test
  @TestTransaction
  void directoryUsesJournalOrderWhenVersionOrderDiffersOrTheLatestRunIsIncomplete() {
    Organization org = org("repo-order", "Repository Order");
    User member = user("repo-reader");
    membership(org, member, OrgMember.Role.member);
    Stack prod = stack(org, "app", "prod", Stack.VISIBILITY_INTERNAL, Map.of());
    Instant time = Instant.now().minusSeconds(60);
    // Leases can finish out of version order.
    stateVersion(prod, member, 2, 3, time.plusSeconds(1), repository("older"));
    stateVersion(prod, member, 1, 4, time, repository("head"));
    em.flush();
    assertEquals("head", directoryFinder.find(member.id, org.name).projects().getFirst().vcsRepo());

    // A no-op at the same journal position wins by version.
    stateVersion(prod, member, 3, 4, time.plusSeconds(2), repository("tie"));
    em.flush();
    assertEquals("tie", directoryFinder.find(member.id, org.name).projects().getFirst().vcsRepo());

    StackUpdate pending =
        update(
            prod,
            StackUpdate.Kind.UPDATE,
            StackUpdate.Status.IN_PROGRESS,
            false,
            4,
            time.plusSeconds(3),
            member,
            null);
    pending.tags = repository("pending");
    em.flush();
    var project = directoryFinder.find(member.id, org.name).projects().getFirst();
    assertEquals("tie", project.vcsRepo());
    assertEquals(1, project.runningCount());

    pending.status = StackUpdate.Status.CANCELLED;
    pending.endedAt = time.plusSeconds(4);
    em.flush();
    var cancelled = directoryFinder.find(member.id, org.name).projects().getFirst();
    assertEquals("tie", cancelled.vcsRepo());
    assertEquals(0, cancelled.runningCount());
  }

  @Test
  @TestTransaction
  void directoryGroupsTerraformWorkspacesByRootModuleAcrossProjects() {
    Organization org = org("dir-tofu", "Dir Tofu");
    User member = user("dir-tofu-member");
    membership(org, member, OrgMember.Role.member);
    Map<String, String> network =
        Map.of(
            "vcs:kind", "github.com",
            "vcs:owner", "Acme",
            "vcs:repo", "infra",
            "vcs:root", "cloud/network");
    Map<String, String> networkOtherCase =
        Map.of(
            "vcs:kind", "github.com",
            "vcs:owner", "acme",
            "vcs:repo", "Infra",
            "vcs:root", "./cloud/network/");
    stack(org, Workspace.Kind.tofu, "default", "net-prod", Stack.VISIBILITY_INTERNAL, network);
    stack(
        org,
        Workspace.Kind.tofu,
        "platform",
        "net-dev",
        Stack.VISIBILITY_INTERNAL,
        networkOtherCase);
    Stack scratch =
        stack(
            org,
            Workspace.Kind.tofu,
            "sandbox",
            "scratch",
            Stack.VISIBILITY_INTERNAL,
            Map.of("vcs:owner", "partial", "gitHub:repo", "other"));
    stateVersion(scratch, member, 1, Instant.now(), repository("apply"));
    preview(scratch, member, Instant.now(), Map.of("vcs:owner", "plan", "vcs:repo", "infra"));
    stack(org, Workspace.Kind.tofu, "sandbox", "scratch-2", Stack.VISIBILITY_INTERNAL, Map.of());
    stack(org, "checkout", "dev", Stack.VISIBILITY_INTERNAL, Map.of());
    em.flush();
    em.clear();

    WorkspaceDirectoryFinder.DirectoryResult result = directoryFinder.find(member.id, "dir-tofu");

    assertEquals(5, result.overview().stacks());
    List<WorkspaceDirectoryFinder.ProjectDirectoryEntry> entries = result.projects();
    assertEquals(3, entries.size());

    var pulumi = entries.stream().filter(e -> e.kind().equals("pulumi")).findFirst().orElseThrow();
    assertEquals("checkout", pulumi.project());
    assertTrue(pulumi.workspaceNames().isEmpty());
    assertEquals(0, pulumi.unknownCount());

    var rootModule = entries.stream().filter(e -> e.vcsRepo() != null).findFirst().orElseThrow();
    assertEquals("tofu", rootModule.kind());
    assertEquals("cloud/network", rootModule.vcsRoot());
    assertEquals(2, rootModule.stackCount());
    assertEquals(0, rootModule.unknownCount());
    assertEquals(List.of("default", "platform"), rootModule.hcpProjects());
    assertEquals(
        List.of("net-dev", "net-prod"), rootModule.workspaceNames().stream().sorted().toList());

    var unlinked =
        entries.stream()
            .filter(e -> e.kind().equals("tofu") && e.vcsRepo() == null)
            .findFirst()
            .orElseThrow();
    assertEquals("sandbox", unlinked.project());
    assertEquals(2, unlinked.stackCount());
    assertEquals(0, unlinked.unknownCount());
    assertEquals(List.of("sandbox"), unlinked.hcpProjects());
    assertEquals(
        2,
        directoryFinder
            .terraformLeaf(member.id, org.name, null, null, null, null, "sandbox")
            .size());
  }

  @Test
  @TestTransaction
  void aTerraformLeafPagesItsWorkspacesAsTheDirectoryGroupsThem() {
    Organization org = org("leaf-tofu", "Leaf Tofu");
    User member = user("leaf-tofu-member");
    membership(org, member, OrgMember.Role.member);
    Map<String, String> network =
        Map.of(
            "vcs:kind", "github.com",
            "vcs:owner", "acme",
            "vcs:repo", "infra",
            "vcs:root", "cloud/network");
    Map<String, String> networkOtherCase =
        Map.of(
            "vcs:kind", "GitHub.com",
            "vcs:owner", "Acme",
            "vcs:repo", "Infra",
            "vcs:root", "./cloud/network/");
    Stack locked = null;
    for (int i = 0; i < 120; i++) {
      locked =
          stack(
              org,
              Workspace.Kind.tofu,
              i % 2 == 0 ? "default" : "platform",
              String.format("net-%03d", i),
              Stack.VISIBILITY_INTERNAL,
              i % 3 == 0 ? networkOtherCase : network);
    }
    // A running workspace leads the first page.
    lock(locked, "ci", Instant.now());
    stack(org, Workspace.Kind.tofu, "default", "net-private", Stack.VISIBILITY_PRIVATE, network);
    Map<String, String> otherRoot = new java.util.HashMap<>(network);
    otherRoot.put("vcs:root", "cloud/dns");
    stack(org, Workspace.Kind.tofu, "default", "dns", Stack.VISIBILITY_INTERNAL, otherRoot);
    stack(org, Workspace.Kind.tofu, "default", "scratch", Stack.VISIBILITY_INTERNAL, Map.of());
    Map<String, String> oddRoot = new java.util.HashMap<>(network);
    oddRoot.put("vcs:root", "/./edge/");
    stack(org, Workspace.Kind.tofu, "default", "edge", Stack.VISIBILITY_INTERNAL, oddRoot);
    em.flush();
    em.clear();

    var first =
        workspaceListFinder.terraformLeafPaged(
            member.id,
            "leaf-tofu",
            "github.com",
            "ACME",
            "infra",
            "cloud/network/",
            null,
            null,
            1,
            50);
    var running =
        workspaceListFinder.terraformLeafPaged(
            member.id,
            "leaf-tofu",
            "github.com",
            "acme",
            "infra",
            "cloud/network",
            null,
            "running",
            1,
            50);
    assertEquals(1, running.total());
    assertEquals("net-119", running.items().getFirst().stackName());
    assertEquals(120, first.total());
    assertEquals(50, first.items().size());
    assertEquals("net-119", first.items().get(0).stackName());
    assertEquals("net-000", first.items().get(1).stackName());
    assertEquals("net-048", first.items().get(49).stackName());
    var past =
        workspaceListFinder.terraformLeafPaged(
            member.id,
            "leaf-tofu",
            "github.com",
            "acme",
            "infra",
            "cloud/network",
            null,
            null,
            9,
            50);
    assertEquals(3, past.page());
    assertEquals(20, past.items().size());
    assertEquals("net-118", past.items().get(19).stackName());

    var leaf =
        directoryFinder.find(member.id, "leaf-tofu").projects().stream()
            .filter(e -> "cloud/network".equals(e.vcsRoot()))
            .findFirst()
            .orElseThrow();
    assertEquals(first.total(), leaf.stackCount());
    // The root the directory reports finds the same workspaces.
    var edge =
        directoryFinder.find(member.id, "leaf-tofu").projects().stream()
            .filter(e -> "edge".equals(e.project()))
            .findFirst()
            .orElseThrow();
    var edgePage =
        workspaceListFinder.terraformLeafPaged(
            member.id,
            "leaf-tofu",
            "github.com",
            "acme",
            "infra",
            edge.vcsRoot(),
            null,
            null,
            1,
            50);
    assertEquals(List.of("edge"), edgePage.items().stream().map(w -> w.stackName()).toList());

    var platform =
        workspaceListFinder.terraformLeafPaged(
            member.id,
            "leaf-tofu",
            "github.com",
            "acme",
            "infra",
            "cloud/network",
            "platform",
            null,
            1,
            50);
    assertEquals(60, platform.total());
    assertTrue(platform.items().stream().allMatch(w -> w.projectName().equals("platform")));

    var unlinked =
        workspaceListFinder.terraformLeafPaged(
            member.id, "leaf-tofu", null, null, null, null, "default", null, 1, 50);
    assertEquals(List.of("scratch"), unlinked.items().stream().map(w -> w.stackName()).toList());
  }

  @Test
  @TestTransaction
  void recentUpdatesPrioritizesRunningAndHidesPreviewsByDefault() {
    Organization org = org("recent-org", "Recent Org");
    Organization otherOrg = org("recent-other", "Recent Other");
    User user = user("recent-user");
    membership(org, user, OrgMember.Role.owner);

    Stack stack = stack(org, "infra", "prod", Stack.VISIBILITY_INTERNAL, Map.of());
    Stack hiddenStack = stack(otherOrg, "hidden", "prod", Stack.VISIBILITY_INTERNAL, Map.of());

    StackUpdate appliedOld =
        update(
            stack,
            StackUpdate.Kind.UPDATE,
            StackUpdate.Status.SUCCEEDED,
            false,
            1,
            Instant.parse("2026-08-01T10:00:00Z"),
            user,
            null);
    String ciRun = "https://github.com/acme/infra/actions/runs/7";
    StackUpdate preview =
        update(
            stack,
            StackUpdate.Kind.PREVIEW,
            StackUpdate.Status.SUCCEEDED,
            true,
            0,
            Instant.parse("2026-08-01T11:00:00Z"),
            user,
            Map.of("environment", Map.of("ci.pr.number", "418", "ci.build.url", ciRun)));
    StackUpdate failed =
        update(
            stack,
            StackUpdate.Kind.UPDATE,
            StackUpdate.Status.FAILED,
            false,
            2,
            Instant.parse("2026-08-01T11:30:00Z"),
            user,
            null);
    StackUpdate running =
        update(
            stack,
            StackUpdate.Kind.UPDATE,
            StackUpdate.Status.IN_PROGRESS,
            false,
            3,
            Instant.parse("2026-08-01T12:00:00Z"),
            user,
            Map.of("environment", Map.of("ci.pr.number", "419")));
    StackUpdate runningPreview =
        update(
            stack,
            StackUpdate.Kind.PREVIEW,
            StackUpdate.Status.IN_PROGRESS,
            true,
            0,
            Instant.parse("2026-08-01T12:01:00Z"),
            user,
            null);
    update(
        hiddenStack,
        StackUpdate.Kind.UPDATE,
        StackUpdate.Status.SUCCEEDED,
        false,
        1,
        Instant.parse("2026-08-01T12:05:00Z"),
        user,
        null);
    em.flush();
    em.clear();

    // Default: previews hidden
    var withoutPreviews = recentUpdatesFinder.find(user.id, null, false, null, 25);
    assertEquals(List.of(running.id), withoutPreviews.running().stream().map(r -> r.id()).toList());
    assertEquals(419L, withoutPreviews.running().getFirst().prNumber());
    assertEquals(
        List.of(failed.id, appliedOld.id),
        withoutPreviews.recent().stream().map(r -> r.id()).toList());

    // Previews toggled on
    var withPreviews = recentUpdatesFinder.find(user.id, null, true, null, 25);
    assertEquals(
        List.of(runningPreview.id, running.id),
        withPreviews.running().stream().map(r -> r.id()).toList());
    assertEquals(
        List.of(failed.id, preview.id, appliedOld.id),
        withPreviews.recent().stream().map(r -> r.id()).toList());
    assertEquals("acme/infra", withPreviews.recent().get(1).githubRepository());
    assertEquals(418L, withPreviews.recent().get(1).prNumber());
    assertNull(withPreviews.recent().get(1).version());

    // Failed filter
    var failedOnly = recentUpdatesFinder.find(user.id, "recent-org", false, "failed", 25);
    assertTrue(failedOnly.running().isEmpty());
    assertEquals(List.of(failed.id), failedOnly.recent().stream().map(r -> r.id()).toList());
  }

  @Test
  void recentUpdatesRejectsTheDriftedStatus() {
    String cookie = login(PASSWORD).statusCode(200).extract().cookie(COOKIE);
    Map.of("drifted", 400, "running", 200, "failed", 200)
        .forEach(
            (status, expected) ->
                given()
                    .cookie(COOKIE, cookie)
                    .queryParam("status", status)
                    .when()
                    .get("/api/workspaces/updates/recent")
                    .then()
                    .statusCode(expected));
  }

  private Organization org(String name, String displayName) {
    Organization org = new Organization();
    org.name = name;
    org.displayName = displayName;
    org.persist();
    return org;
  }

  private User user(String sub) {
    User user = new User();
    user.iss = "https://idp.example.test";
    user.sub = sub;
    user.email = sub + "@example.test";
    user.displayName = "User " + sub;
    user.persist();
    return user;
  }

  private void membership(Organization org, User user, OrgMember.Role role) {
    OrgMember member = new OrgMember();
    member.orgId = org.id;
    member.userId = user.id;
    member.role = role;
    member.persist();
  }

  private void grantRead(Organization org, User user, Stack stack) {
    PolicyGrant grant = new PolicyGrant();
    grant.orgId = org.id;
    grant.principalUserId = user.id;
    grant.resourceStackId = stack.id;
    grant.templateId = "StackReadResourcePolicy";
    grant.persist();
  }

  private Stack stack(
      Organization org,
      String projectName,
      String stackName,
      String visibility,
      Map<String, String> tags) {
    return stack(org, Workspace.Kind.pulumi, projectName, stackName, visibility, tags);
  }

  private Stack stack(
      Organization org,
      Workspace.Kind kind,
      String projectName,
      String stackName,
      String visibility,
      Map<String, String> tags) {
    Project project =
        Project.<Project>find("orgId = ?1 and kind = ?2 and name = ?3", org.id, kind, projectName)
            .firstResult();
    if (project == null) {
      project = new Project();
      project.orgId = org.id;
      project.kind = kind;
      project.name = projectName;
      project.persist();
    }
    Workspace workspace = new Workspace();
    workspace.orgId = org.id;
    workspace.kind = kind;
    workspace.persist();

    Stack stack = new Stack();
    stack.orgId = org.id;
    stack.projectId = project.id;
    stack.workspaceId = workspace.id;
    stack.kind = kind;
    stack.name = stackName;
    stack.visibility = visibility;
    stack.tags = tags;
    stack.persist();

    StackState state = new StackState();
    state.stackId = stack.id;
    state.persist();
    return stack;
  }

  private void snapshotResources(Stack stack, int count) {
    ArrayNode resources = JsonNodeFactory.instance.arrayNode();
    for (int i = 0; i < count; i++) {
      resources.addObject().put("urn", "urn:pulumi:dev::proj::custom:r::r" + i);
    }
    Snapshot snapshot = new Snapshot();
    snapshot.stackId = stack.id;
    snapshot.version = 1;
    snapshot.compactedFromJournalSeq = 0;
    snapshot.resourceCount = count;
    snapshot.checkpoint = JsonNodeFactory.instance.objectNode().set("resources", resources);
    snapshot.persist();

    StackState state = StackState.<StackState>find("stackId", stack.id).singleResult();
    state.baseSnapshotId = snapshot.id;
    state.baseSnapshotVersion = 1;
  }

  private static Map<String, Object> repository(String name) {
    return Map.of("vcs:owner", "acme", "vcs:repo", name);
  }

  private void stateVersion(
      Stack stack, User actor, int version, Instant time, Map<String, Object> tags) {
    stateVersion(stack, actor, version, version, time, tags);
  }

  private void stateVersion(
      Stack stack,
      User actor,
      int version,
      long journalSeq,
      Instant time,
      Map<String, Object> tags) {
    StackState state = StackState.<StackState>find("stackId", stack.id).singleResult();
    state.journalSeq = journalSeq;
    StackUpdate run = new StackUpdate();
    run.stackId = stack.id;
    run.version = version;
    run.kind = tags == null ? StackUpdate.Kind.IMPORT : StackUpdate.Kind.UPDATE;
    run.status = StackUpdate.Status.SUCCEEDED;
    run.startedByUserId = actor.id;
    run.startedAt = time;
    run.endedAt = time;
    run.endJournalSeq = journalSeq;
    run.tags = tags;
    run.persist();
  }

  private void preview(Stack stack, User actor, Instant time, Map<String, Object> tags) {
    StackUpdate run = new StackUpdate();
    run.stackId = stack.id;
    run.dryRun = true;
    run.kind = StackUpdate.Kind.PREVIEW;
    run.status = StackUpdate.Status.SUCCEEDED;
    run.startedByUserId = actor.id;
    run.startedAt = time;
    run.endedAt = time;
    run.tags = tags;
    StackState state = StackState.<StackState>find("stackId", stack.id).singleResult();
    run.endJournalSeq = state.journalSeq;
    run.persist();
  }

  private StackUpdate update(
      Stack stack,
      StackUpdate.Kind kind,
      StackUpdate.Status status,
      boolean dryRun,
      int version,
      Instant startedAt,
      User actor,
      Map<String, Object> metadata) {
    StackUpdate update = new StackUpdate();
    update.stackId = stack.id;
    update.kind = kind;
    update.status = status;
    update.dryRun = dryRun;
    update.version = version;
    update.startedAt = startedAt;
    update.startedByUserId = actor.id;
    update.metadata = metadata;
    update.persist();
    return update;
  }

  private void lock(Stack stack, String lockedBy, Instant lockedAt) {
    StackLock lock = new StackLock();
    lock.stackId = stack.id;
    lock.lockedBy = lockedBy;
    lock.lockTokenHash = UUID.randomUUID().toString().getBytes();
    lock.lockedAt = lockedAt;
    lock.expiresAt = Instant.now().plusSeconds(300);
    lock.maxExpiresAt = Instant.now().plusSeconds(3600);
    lock.heartbeatAt = lockedAt;
    lock.persist();
  }
}
