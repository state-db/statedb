import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type AdminOrganization } from "@/lib/api";
import { AdminOrganizationsPage } from "@/routes/admin-orgs";
import { createTestRouter } from "@/test/dom";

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

function org(name: string, overrides: Partial<AdminOrganization> = {}): AdminOrganization {
  return {
    id: `id-${name}`,
    name,
    displayName: `${name} display`,
    members: 2,
    stacks: 0,
    createdAt: "2026-06-01T10:00:00Z",
    ...overrides,
  };
}

const ORGS = [org("acme", { stacks: 4, members: 7 }), org("beta")];

function renderPage(orgs: AdminOrganization[] = ORGS) {
  spyOn(api.admin.orgs, "list").mockImplementation(() => Promise.resolve(orgs));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AdminOrganizationsPage />
      </QueryClientProvider>
    ),
    "/console/admin/orgs",
  );
  render(<Provider />);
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

describe("Admin organizations page", () => {
  test("names every control and blocks deleting an organization that has stacks", async () => {
    renderPage();
    await screen.findByRole("table", { name: "Organizations" });

    const labels = namedControls();
    for (const label of [
      "Create organization",
      "Sort by Name",
      "Delete organization acme",
      "Delete organization beta",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    expect(screen.getByRole("button", { name: "Delete organization acme" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "Delete organization beta" }).hasAttribute("disabled")).toBe(false);
    expect(screen.getByLabelText("Why acme cannot be deleted")).toBeTruthy();
    expect(screen.queryByLabelText("Why beta cannot be deleted")).toBeNull();
    expect(screen.getByRole("link", { name: "7 members in acme" }).getAttribute("href")).toBe(
      "/console/admin/orgs/acme",
    );
  });

  test("validates the new organization before creating it", async () => {
    const create = spyOn(api.admin.orgs, "create").mockImplementation((input) =>
      Promise.resolve(org(input.name, { displayName: input.displayName })),
    );
    renderPage();
    await screen.findByRole("table", { name: "Organizations" });

    const opened = await agent.act({ steps: [{ ref: "Create organization", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "New organization" });

    fireEvent.click(within(dialog).getByRole("button", { name: "Create" }));
    await within(dialog).findByText("Enter a name.");
    expect(within(dialog).getByText("Enter a display name.")).toBeTruthy();
    expect(create).not.toHaveBeenCalled();

    const reserved = await agent.act({
      steps: [
        { ref: "Organization name", action: "setValue", args: ["console"] },
        { ref: "Organization display name", action: "setValue", args: ["Platform team"] },
      ],
    });
    expect(reserved.ok, reserved.error?.message).toBe(true);
    await within(dialog).findByText("console is reserved.");

    const filled = await agent.act({
      steps: [
        { ref: "Organization name", action: "setValue", args: ["platform"] },
        { ref: "Create", action: "press" },
      ],
    });
    expect(filled.ok, filled.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(create.mock.calls[0][0]).toEqual({ name: "platform", displayName: "Platform team" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });

  test("keeps the dialog open when creation fails and resets it on cancel", async () => {
    const create = spyOn(api.admin.orgs, "create").mockImplementation(() =>
      Promise.reject(new Error("name taken")),
    );
    renderPage();
    const trigger = await screen.findByRole("button", { name: "Create organization" });

    fireEvent.click(trigger);
    await screen.findByRole("dialog", { name: "New organization" });
    await agent.act({
      steps: [
        { ref: "Organization name", action: "setValue", args: ["beta"] },
        { ref: "Organization display name", action: "setValue", args: ["Beta again"] },
        { ref: "Create", action: "press" },
      ],
    });
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    const dialog = screen.getByRole("dialog", { name: "New organization" });
    expect(within(dialog).getByLabelText<HTMLInputElement>("Organization name").value).toBe("beta");

    fireEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(trigger));

    fireEvent.click(trigger);
    const reopened = await screen.findByRole("dialog", { name: "New organization" });
    expect(within(reopened).getByLabelText<HTMLInputElement>("Organization name").value).toBe("");
  });

  test("deletes only after the name is typed and the person approves", async () => {
    const remove = spyOn(api.admin.orgs, "delete").mockImplementation(() => Promise.resolve());
    renderPage();
    await screen.findByRole("table", { name: "Organizations" });

    const opened = await agent.act({ steps: [{ ref: "Delete organization beta", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("alertdialog", { name: "Delete beta?" });
    expect(within(dialog).getByRole("button", { name: "Delete forever" }).hasAttribute("disabled")).toBe(true);

    const typed = await agent.act({ steps: [{ ref: "Organization name", action: "setValue", args: ["beta"] }] });
    expect(typed.ok, typed.error?.message).toBe(true);

    const steps = [{ ref: "Delete beta?", action: "press", args: ["Delete forever"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(remove).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(remove).toHaveBeenCalledTimes(1));
    expect(remove.mock.calls[0][0]).toBe("id-beta");
  });
});
