import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkToaster } from "@/components/sdk/controls";
import {
  api,
  redirectToLogin,
  resetLoginRedirectForTest,
  UnauthorizedError,
  type ApiToken,
} from "@/lib/api";
import { createQueryClient } from "@/lib/query-client";
import { AccountTokensPage } from "@/routes/account-tokens";
import { assertNoLabelCollisions } from "@/test/agent";

let approveConfirm = false;
const agent = createAgent({
  allow: (step) => !step.confirm || approveConfirm,
});

const RAW_TOKEN = "pul-0123456789abcdef0123456789abcdef";

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  approveConfirm = false;
  resetLoginRedirectForTest();
});

function token(id: string, description: string, overrides: Partial<ApiToken> = {}): ApiToken {
  const now = Date.now();
  return {
    id,
    description,
    kind: "oidc",
    createdAt: new Date(now - 3_600_000).toISOString(),
    expiresAt: new Date(now + 20 * 3_600_000).toISOString(),
    lastUsedAt: null,
    ...overrides,
  };
}

function renderPage(tokens: ApiToken[]) {
  spyOn(api.cliConnection, "get").mockImplementation(() => Promise.resolve({ publicBaseUrl: null }));
  spyOn(api.tokens, "list").mockImplementation(() => Promise.resolve(tokens));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <AccountTokensPage />
    </QueryClientProvider>,
  );
}

function namedControls() {
  return assertNoLabelCollisions(agent).map((entry) => entry.label);
}

function descriptions() {
  const table = screen.getByRole("table", { name: "Tokens" });
  return within(table)
    .getAllByRole("row")
    .slice(1)
    .map((row) => within(row).getAllByRole("cell")[0].textContent);
}

describe("Account tokens page", () => {
  test("names every control and sorts the table", async () => {
    renderPage([
      token("7f000001-0000-0000-0000-0000aaaaaaaa", "CLI token", { lastUsedAt: new Date().toISOString() }),
      token("7f000001-0000-0000-0000-0000bbbbbbbb", "CLI token"),
      token("7f000001-0000-0000-0000-0000cccccccc", "deploy"),
      token("7f000001-0000-0000-0000-0000dddddddd", "deploy prod"),
    ]);
    await screen.findByRole("table", { name: "Tokens" });

    const labels = namedControls();
    for (const label of [
      "Create CLI token",
      "Sort by Description",
      "Sort by Created",
      "Sort by Expires",
      "Sort by Last used",
      "Revoke token CLI token #aaaaaaaa",
      "Revoke token CLI token #bbbbbbbb",
      "Revoke token deploy #cccccccc",
      "Revoke token deploy prod #dddddddd",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const sorted = await agent.act({ steps: [{ ref: "Sort by Description", action: "press" }] });
    expect(sorted.ok, sorted.error?.message).toBe(true);
    await waitFor(() => expect(descriptions()).toEqual(["CLI token", "CLI token", "deploy", "deploy prod"]));
    const header = screen.getByRole("button", { name: "Sort by Description" }).closest("th")!;
    expect(header.getAttribute("aria-sort")).toBe("ascending");

    await agent.act({ steps: [{ ref: "Sort by Description", action: "press" }] });
    await waitFor(() => expect(header.getAttribute("aria-sort")).toBe("descending"));
    expect(descriptions()).toEqual(["deploy prod", "deploy", "CLI token", "CLI token"]);
  });

  test("covers logging in with Terraform and OpenTofu as well as Pulumi", async () => {
    renderPage([]);
    await screen.findByRole("heading", { name: "Personal access tokens" });

    const host = window.location.host;
    const text = document.body.textContent ?? "";
    expect(text).toContain("Pulumi, Terraform and OpenTofu");
    expect(text).toContain(`export PULUMI_BACKEND_URL=${window.location.origin}/pulumi`);
    expect(text).toContain(`export PULUMI_CONSOLE_DOMAIN=${host}`);
    expect(text).toContain(`terraform login ${host}`);
    expect(text).toContain(`tofu login ${host}`);
    expect(text).toMatch(/TF_TOKEN_|credentials "/);
    namedControls();
  });

  test("revokes a token only after the person approves the confirmation", async () => {
    const revoke = spyOn(api.tokens, "revoke").mockImplementation(() => Promise.resolve());
    renderPage([token("7f000001-0000-0000-0000-0000cccccccc", "build laptop")]);
    await screen.findByRole("button", { name: "Revoke token build laptop #cccccccc" });

    const steps = [{ ref: "Revoke token build laptop #cccccccc", action: "press", args: ["Revoke forever"] }];
    const refused = await agent.act({ steps });
    expect(refused.ok).toBe(false);
    expect(revoke).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(revoke).toHaveBeenCalledTimes(1));
    expect(revoke.mock.calls[0][0]).toBe("7f000001-0000-0000-0000-0000cccccccc");
    await screen.findByText("No tokens yet");
  });

  test("returns focus to the revoke button when the person cancels", async () => {
    const revoke = spyOn(api.tokens, "revoke").mockImplementation(() => Promise.resolve());
    renderPage([token("7f000001-0000-0000-0000-0000cccccccc", "build laptop")]);
    const trigger = await screen.findByRole("button", { name: "Revoke token build laptop #cccccccc" });

    fireEvent.click(trigger);
    const dialog = await screen.findByRole("alertdialog", { name: "Revoke build laptop #cccccccc?" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(trigger));
    expect(revoke).not.toHaveBeenCalled();
  });

  test("shows a new token once, hides it from agents, and lets them dismiss it", async () => {
    const mint = spyOn(api.tokens, "mintCli").mockImplementation(() =>
      Promise.resolve({ id: "dddddddd-4", token: RAW_TOKEN }),
    );
    renderPage([]);
    await screen.findByText("No tokens yet");

    const created = await agent.act({ steps: [{ ref: "Create CLI token", action: "press" }] });
    expect(created.ok, created.error?.message).toBe(true);
    expect(mint).toHaveBeenCalledTimes(1);
    const dialog = await screen.findByRole("dialog", { name: "Your CLI token" });
    expect(dialog.textContent).toContain(RAW_TOKEN);

    const snapshot = JSON.stringify(agent.snapshot());
    expect(snapshot).not.toContain(RAW_TOKEN);
    expect(snapshot).not.toContain("Copy token");
    expect(namedControls()).toContain("Your CLI token");
    const done = screen.getByRole("button", { name: "I've copied it" });
    expect(done.closest("[data-agent-hidden]")).toBeNull();

    const dismissed = await agent.act({ steps: [{ ref: "Your CLI token", action: "close" }] });
    expect(dismissed.ok, dismissed.error?.message).toBe(true);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("button", { name: "Create CLI token" })));
    expect(document.body.textContent).not.toContain(RAW_TOKEN);
  });

  test("ignores backdrop click and Escape on the one-time token dialog and returns focus on dismiss", async () => {
    const user = userEvent.setup();
    spyOn(api.tokens, "mintCli").mockImplementation(() =>
      Promise.resolve({ id: "dddddddd-4", token: RAW_TOKEN }),
    );
    renderPage([]);
    await screen.findByText("No tokens yet");

    const trigger = screen.getByRole("button", { name: "Create CLI token" });
    await user.click(trigger);

    const dialog = await screen.findByRole("dialog", { name: "Your CLI token" });
    expect(dialog.textContent).toContain(RAW_TOKEN);
    await waitFor(() => expect(dialog.contains(document.activeElement)).toBe(true));

    await user.keyboard("{Escape}");
    expect(screen.getByRole("dialog", { name: "Your CLI token" })).toBeTruthy();

    const backdrop = document.querySelector<HTMLElement>('[data-slot="dialog-backdrop"]');
    expect(backdrop).not.toBeNull();
    await user.click(backdrop!);
    expect(screen.getByRole("dialog", { name: "Your CLI token" })).toBeTruthy();

    const done = within(dialog).getByRole("button", { name: "I've copied it" });
    done.focus();
    await user.keyboard("{Enter}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(trigger));
  });

  test("retries a failed load", async () => {
    let calls = 0;
    spyOn(api.tokens, "list").mockImplementation(() => {
      calls += 1;
      return calls <= 3 ? Promise.reject(new Error("backend unavailable")) : Promise.resolve([]);
    });
    const client = createQueryClient({ retryDelay: 0 });
    render(
      <QueryClientProvider client={client}>
        <AccountTokensPage />
      </QueryClientProvider>,
    );
    await screen.findByText("Could not load tokens");
    const retry = await agent.act({ steps: [{ ref: "Retry loading tokens", action: "press" }] });
    expect(retry.ok, retry.error?.message).toBe(true);
    await screen.findByText("No tokens yet");
  });

  test("suppresses load errors and mutation toasts while redirecting on 401", async () => {
    const navigate = mock(() => {});
    spyOn(api.tokens, "list").mockImplementation(() => Promise.reject(new UnauthorizedError()));
    spyOn(api.tokens, "mintCli").mockImplementation(() => Promise.reject(new UnauthorizedError()));
    const client = createQueryClient({
      onUnauthorized: () => redirectToLogin(navigate),
      retryDelay: 0,
    });
    render(
      <QueryClientProvider client={client}>
        <SdkToaster />
        <AccountTokensPage />
      </QueryClientProvider>,
    );

    await waitFor(() => expect(navigate).toHaveBeenCalledTimes(1));
    expect(screen.queryByText("Could not load tokens")).toBeNull();

    const created = await agent.act({ steps: [{ ref: "Create CLI token", action: "press" }] });
    expect(created.ok, created.error?.message).toBe(true);
    await waitFor(() => expect(api.tokens.mintCli).toHaveBeenCalledTimes(1));
    expect(navigate).toHaveBeenCalledTimes(1);
    expect(screen.queryByText("unauthorized")).toBeNull();
  });
});
