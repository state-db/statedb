import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, type OidcProvider } from "@/lib/api";
import { AdminProvidersPage } from "@/routes/admin-providers";
import { assertNoLabelCollisions } from "@/test/agent";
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

const SECRET = "client-secret-value-42";

function provider(name: string, overrides: Partial<OidcProvider> = {}): OidcProvider {
  return {
    id: `id-${name}`,
    name,
    issuerUrl: `https://${name}.example.test`,
    clientId: `${name}-console`,
    scopes: ["openid", "profile", "email"],
    enabled: true,
    envManaged: false,
    createdAt: "2026-06-01T10:00:00Z",
    updatedAt: "2026-06-01T10:00:00Z",
    ...overrides,
  };
}

function renderPage(providers: OidcProvider[]) {
  const list = providers.map((entry) => ({ ...entry }));
  spyOn(api.admin.providers, "list").mockImplementation(() => Promise.resolve(list.map((entry) => ({ ...entry }))));
  const update = spyOn(api.admin.providers, "update").mockImplementation((id, body) => {
    const changed = list.find((entry) => entry.id === id)!;
    Object.assign(changed, body);
    return Promise.resolve({ ...changed });
  });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => (
      <QueryClientProvider client={client}>
        <AdminProvidersPage />
      </QueryClientProvider>
    ),
    "/console/admin/providers",
  );
  render(<Provider />);
  return { update };
}

function namedControls() {
  return assertNoLabelCollisions(agent).map((entry) => entry.label);
}

describe("OIDC providers page", () => {
  test("names every control and keeps env-managed providers read-only", async () => {
    renderPage([
      provider("corp", { id: "00000000-0000-0000-0000-0000corp" }),
      provider("corp-eu", { id: "00000000-0000-0000-0000-00corpeu" }),
      provider("envsso", { id: "00000000-0000-0000-0000-00envsso", envManaged: true }),
    ]);
    await screen.findByRole("table", { name: "OIDC providers" });

    const labels = namedControls();
    for (const label of [
      "Add provider",
      "Filter providers",
      "Sort by Name",
      "Enable corp (#0000corp)",
      "Edit corp (#0000corp)",
      "Copy callback URL for corp (#0000corp)",
      "Enable corp-eu (#00corpeu)",
      "Edit corp-eu (#00corpeu)",
      "Copy callback URL for corp-eu (#00corpeu)",
      "Copy callback URL for envsso (#00envsso)",
      "Why envsso is read-only",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);
    expect(labels).not.toContain("Edit envsso (#00envsso)");
    expect(screen.getByRole("switch", { name: "Enable envsso (#00envsso)" }).hasAttribute("data-disabled")).toBe(true);
  });

  test("validates and creates a provider without exposing the secret", async () => {
    const create = spyOn(api.admin.providers, "create").mockImplementation((body) =>
      Promise.resolve(provider(body.name ?? "new", { enabled: false })),
    );
    renderPage([]);
    await screen.findByText("No OIDC providers");

    const opened = await agent.act({ steps: [{ ref: "Add provider", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Add an OIDC provider" });

    fireEvent.click(within(dialog).getByRole("button", { name: "Create provider" }));
    await within(dialog).findByText("Name is required.");
    for (const message of ["Issuer URL is required.", "Client ID is required.", "Client secret is required."]) {
      expect(within(dialog).getByText(message)).toBeTruthy();
    }

    const invalid = await agent.act({
      steps: [
        { ref: "Provider name", action: "setValue", args: ["Company SSO"] },
        { ref: "Issuer URL", action: "setValue", args: ["id.example.test"] },
        { ref: "Scopes", action: "setValue", args: ["profile"] },
      ],
    });
    expect(invalid.ok, invalid.error?.message).toBe(true);
    expect(within(dialog).getByText("Use 1–63 lowercase letters, numbers, or hyphens.")).toBeTruthy();
    expect(within(dialog).getByText("Enter an absolute HTTP(S) URL.")).toBeTruthy();
    expect(within(dialog).getByText("Scopes must include openid.")).toBeTruthy();
    expect(create).not.toHaveBeenCalled();

    const filled = await agent.act({
      steps: [
        { ref: "Provider name", action: "setValue", args: ["company-sso"] },
        { ref: "Issuer URL", action: "setValue", args: ["https://id.example.test"] },
        { ref: "Client ID", action: "setValue", args: ["console"] },
        { ref: "Client secret", action: "setValue", args: [SECRET] },
        { ref: "Scopes", action: "setValue", args: ["openid, email, email"] },
      ],
    });
    expect(filled.ok, filled.error?.message).toBe(true);
    expect(JSON.stringify(agent.snapshot())).not.toContain(SECRET);

    const created = await agent.act({ steps: [{ ref: "Create provider", action: "press" }] });
    expect(created.ok, created.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledTimes(1));
    expect(create.mock.calls[0][0]).toEqual({
      name: "company-sso",
      issuerUrl: "https://id.example.test",
      clientId: "console",
      clientSecret: SECRET,
      scopes: ["openid", "email"],
      enabled: false,
    });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });

  test("edits a provider and keeps the saved secret when left blank", async () => {
    const { update } = renderPage([provider("corp")]);
    await screen.findByRole("table", { name: "OIDC providers" });

    const opened = await agent.act({ steps: [{ ref: "Edit corp (#id-corp)", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    await screen.findByRole("dialog", { name: "Edit OIDC provider corp (#id-corp)" });
    namedControls();

    const saved = await agent.act({
      steps: [
        { ref: "Client ID", action: "setValue", args: ["corp-console-2"] },
        { ref: "Save changes", action: "press" },
      ],
    });
    expect(saved.ok, saved.error?.message).toBe(true);
    await waitFor(() => expect(update).toHaveBeenCalledTimes(1));
    expect(update.mock.calls[0].slice(0, 2)).toEqual([
      "id-corp",
      {
        name: "corp",
        issuerUrl: "https://corp.example.test",
        clientId: "corp-console-2",
        clientSecret: undefined,
        scopes: ["openid", "profile", "email"],
      },
    ]);
  });

  test("toggles a provider and asks before disabling the last enabled one", async () => {
    const { update } = renderPage([provider("corp"), provider("backup", { enabled: false })]);
    await screen.findByRole("table", { name: "OIDC providers" });

    const enabled = await agent.act({ steps: [{ ref: "Enable backup (#d-backup)", action: "toggle" }] });
    expect(enabled.ok, enabled.error?.message).toBe(true);
    await waitFor(() => expect(update).toHaveBeenCalledTimes(1));
    expect(update.mock.calls[0].slice(0, 2)).toEqual(["id-backup", { enabled: true }]);

    const disabledOne = await agent.act({ steps: [{ ref: "Enable backup (#d-backup)", action: "toggle" }] });
    expect(disabledOne.ok, disabledOne.error?.message).toBe(true);
    await waitFor(() => expect(update).toHaveBeenCalledTimes(2));

    const lastOff = await agent.act({ steps: [{ ref: "Enable corp (#id-corp)", action: "toggle" }] });
    expect(lastOff.ok, lastOff.error?.message).toBe(true);
    await screen.findByRole("alertdialog", { name: "Disable the last OIDC provider?" });
    expect(update).toHaveBeenCalledTimes(2);

    const steps = [{ ref: "Disable provider", action: "press" }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(update).toHaveBeenCalledTimes(2);

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(update).toHaveBeenCalledTimes(3));
    expect(update.mock.calls[2].slice(0, 2)).toEqual(["id-corp", { enabled: false }]);
  });

  test("cancelling the last-provider confirmation leaves it enabled", async () => {
    const { update } = renderPage([provider("corp")]);
    await screen.findByRole("table", { name: "OIDC providers" });

    fireEvent.click(screen.getByRole("switch", { name: "Enable corp (#id-corp)" }));
    const dialog = await screen.findByRole("alertdialog", { name: "Disable the last OIDC provider?" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    expect(screen.getByRole("switch", { name: "Enable corp (#id-corp)" }).getAttribute("aria-checked")).toBe("true");
    expect(update).not.toHaveBeenCalled();
  });
});
