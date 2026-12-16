import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type OrganizationMember, type UserCandidate } from "@/lib/api";
import { OrganizationMembersPage } from "@/routes/org-members";

let approveConfirm = false;
const agent = createAgent({
  allow: (step) => !step.confirm || approveConfirm,
});

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  approveConfirm = false;
});

function member(email: string, overrides: Partial<OrganizationMember> = {}): OrganizationMember {
  return {
    userId: `u-${email.split("@")[0]}`,
    email,
    displayName: null,
    role: "member",
    joinedAt: "2026-06-01T10:00:00Z",
    grants: [],
    ...overrides,
  };
}

const MEMBERS = [
  member("alice@acme.test", { role: "owner", displayName: "Alice" }),
  member("bob@acme.test"),
  member("gus@acme.test", {
    role: "guest",
    grants: [
      { stackId: "s1", project: "network", stack: "prod", template: "read", createdAt: "2026-06-01T10:00:00Z" },
      { stackId: "s2", project: "network", stack: "dev", template: "write", createdAt: "2026-06-01T10:00:00Z" },
    ],
  }),
];

const CANDIDATES: UserCandidate[] = [
  { id: "u-carol", email: "carol@acme.test", displayName: "Carol" },
  { id: "u-dan", email: "dan@acme.test", displayName: null },
];

function renderPage(members: OrganizationMember[] = MEMBERS) {
  spyOn(api.orgs.members, "list").mockImplementation(() => Promise.resolve(members.map((entry) => ({ ...entry }))));
  spyOn(api.orgs.members, "candidates").mockImplementation(() => Promise.resolve(CANDIDATES));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <OrganizationMembersPage org="acme" />
    </QueryClientProvider>,
  );
}

function namedControls() {
  const entries = agent
    .snapshot()
    .filter((entry) => !entry.offPage && entry.component !== "more" && entry.component !== "closed");
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  return entries.map((entry) => entry.label);
}

describe("Organization members page", () => {
  test("names every control and locks the last owner", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Members" });

    const labels = namedControls();
    for (const label of [
      "Add member",
      "Role for alice@acme.test",
      "Role for bob@acme.test",
      "Role for gus@acme.test",
      "Remove alice@acme.test",
      "Remove bob@acme.test",
      "Show 2 granted stacks for gus@acme.test",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    expect(screen.getByRole("button", { name: "Remove alice@acme.test" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "Remove bob@acme.test" }).hasAttribute("disabled")).toBe(false);
    expect(screen.getByLabelText("Why alice@acme.test cannot be changed or removed")).toBeTruthy();
    const ownerRole = await agent.act({
      steps: [{ ref: "Role for alice@acme.test", action: "setValue", args: ["member"] }],
    });
    expect(ownerRole.ok).toBe(false);
  });

  test("changes a member's role", async () => {
    const members = MEMBERS.map((entry) => ({ ...entry }));
    const update = spyOn(api.orgs.members, "update").mockImplementation((_org, userId, role) => {
      const changed = members.find((entry) => entry.userId === userId)!;
      changed.role = role;
      return Promise.resolve(changed);
    });
    renderPage(members);
    await screen.findByRole("table", { name: "Members" });

    const result = await agent.act({
      steps: [{ ref: "Role for bob@acme.test", action: "setValue", args: ["viewer"] }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(update).toHaveBeenCalledTimes(1));
    expect(update.mock.calls[0].slice(0, 3)).toEqual(["acme", "u-bob", "viewer"]);
    expect(screen.getByRole("combobox", { name: "Role for bob@acme.test" }).textContent).toContain("Viewer");
  });

  test("shows a guest's grants on request", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Members" });
    expect(screen.queryByText("network/prod")).toBeNull();

    const result = await agent.act({
      steps: [{ ref: "Show 2 granted stacks for gus@acme.test", action: "toggle" }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await screen.findByText("network/prod");
    expect(screen.getByText("network/dev")).toBeTruthy();
  });

  test("adds a member chosen from the candidate list", async () => {
    const add = spyOn(api.orgs.members, "add").mockImplementation((_org, userId, role) =>
      Promise.resolve(member(`${userId}@acme.test`, { role })),
    );
    renderPage();
    await screen.findByRole("table", { name: "Members" });

    const opened = await agent.act({ steps: [{ ref: "Add member", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Add a member to acme" });

    fireEvent.click(within(dialog).getByRole("button", { name: "Add to organization" }));
    const userError = await within(dialog).findByText("Choose a user to add.");
    const userInput = within(dialog).getByRole("combobox", { name: "User to add" });
    expect(userInput.getAttribute("aria-required")).toBe("true");
    expect(userInput.getAttribute("aria-invalid")).toBe("true");
    expect(userError.id).toBeTruthy();
    expect(userInput.getAttribute("aria-describedby")?.split(/\s+/)).toContain(userError.id);
    expect(add).not.toHaveBeenCalled();

    await waitFor(() => expect(api.orgs.members.candidates).toHaveBeenCalled());
    const selectedUser = await agent.act({
      steps: [{ ref: "User to add", action: "setValue", args: ["u-carol"] }],
    });
    expect(selectedUser.ok, selectedUser.error?.message).toBe(true);
    expect(userInput.getAttribute("aria-invalid")).toBeNull();
    expect(within(dialog).queryByText("Choose a user to add.")).toBeNull();
    expect(userInput.getAttribute("aria-describedby")?.split(/\s+/) ?? []).not.toContain(userError.id);

    const chosen = await agent.act({
      steps: [
        { ref: "Role for the new member", action: "setValue", args: ["guest"] },
        { ref: "Add to organization", action: "press" },
      ],
    });
    expect(chosen.ok, chosen.error?.message).toBe(true);
    await waitFor(() => expect(add).toHaveBeenCalledTimes(1));
    expect(add.mock.calls[0].slice(0, 3)).toEqual(["acme", "u-carol", "guest"]);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });

  test("shows a retryable error when loading candidates fails", async () => {
    const members = MEMBERS.map((entry) => ({ ...entry }));
    spyOn(api.orgs.members, "list").mockImplementation(() => Promise.resolve(members));
    const candidates = spyOn(api.orgs.members, "candidates")
      .mockRejectedValueOnce(new Error("directory unavailable"))
      .mockResolvedValueOnce(CANDIDATES);
    const add = spyOn(api.orgs.members, "add").mockImplementation((_org, userId, role) =>
      Promise.resolve(member(`${userId}@acme.test`, { role })),
    );
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <OrganizationMembersPage org="acme" />
      </QueryClientProvider>,
    );
    await screen.findByRole("table", { name: "Members" });

    const opened = await agent.act({ steps: [{ ref: "Add member", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Add a member to acme" });

    await within(dialog).findByRole("alert");
    expect(within(dialog).getByText("Could not load users")).toBeTruthy();
    expect(within(dialog).getByText("directory unavailable")).toBeTruthy();
    expect(within(dialog).queryByText("No users found.")).toBeNull();

    const retried = await agent.act({ steps: [{ ref: "Retry loading users", action: "press" }] });
    expect(retried.ok, retried.error?.message).toBe(true);
    await waitFor(() => expect(candidates).toHaveBeenCalledTimes(2));
    await within(dialog).findByRole("combobox", { name: "User to add" });
    expect(within(dialog).queryByText("Choose a user to add.")).toBeNull();
    expect(add).not.toHaveBeenCalled();
  });

  test("keeps the add-member dialog open until the member list refreshes", async () => {
    let resolveRefresh!: (rows: OrganizationMember[]) => void;
    const list = spyOn(api.orgs.members, "list")
      .mockResolvedValueOnce(MEMBERS)
      .mockImplementationOnce(
        () =>
          new Promise<OrganizationMember[]>((resolve) => {
            resolveRefresh = resolve;
          }),
      );
    spyOn(api.orgs.members, "candidates").mockResolvedValue(CANDIDATES);
    spyOn(api.orgs.members, "add").mockResolvedValue(member("carol@acme.test", { role: "member" }));
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <OrganizationMembersPage org="acme" />
      </QueryClientProvider>,
    );
    await screen.findByRole("table", { name: "Members" });

    await agent.act({ steps: [{ ref: "Add member", action: "press" }] });
    await screen.findByRole("dialog", { name: "Add a member to acme" });
    await waitFor(() => expect(api.orgs.members.candidates).toHaveBeenCalled());

    await agent.act({
      steps: [
        { ref: "User to add", action: "setValue", args: ["u-carol"] },
        { ref: "Add to organization", action: "press" },
      ],
    });
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
    expect(screen.getByRole("dialog", { name: "Add a member to acme" })).toBeTruthy();

    resolveRefresh([...MEMBERS, member("carol@acme.test", { displayName: "Carol" })]);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(screen.getByText("carol@acme.test")).toBeTruthy();
  });

  test("removes a member only after the person approves", async () => {
    const remove = spyOn(api.orgs.members, "remove").mockImplementation(() => Promise.resolve());
    renderPage();
    await screen.findByRole("table", { name: "Members" });

    const steps = [{ ref: "Remove bob@acme.test", action: "press", args: ["Remove member"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(remove).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(remove).toHaveBeenCalledTimes(1));
    expect(remove.mock.calls[0].slice(0, 2)).toEqual(["acme", "u-bob"]);
  });
});
