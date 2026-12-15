import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { api, redirectToLogin, resetLoginRedirectForTest, UnauthorizedError, type AuthProviders } from "@/lib/api";
import { createQueryClient } from "@/lib/query-client";
import { LoginPage } from "@/routes/login";

const agent = createAgent();
const PASSWORD = "correct horse battery staple";

afterEach(() => {
  cleanup();
  mock.restore();
  toast.dismiss();
  window.localStorage.clear();
  resetLoginRedirectForTest();
  window.history.replaceState(null, "", "/");
});

function renderLogin(providers: AuthProviders | Error, search = "") {
  window.history.replaceState(null, "", `/console/login${search}`);
  spyOn(api.auth.providers, "list").mockImplementation(() =>
    providers instanceof Error ? Promise.reject(providers) : Promise.resolve(providers),
  );
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <LoginPage />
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

describe("Login page", () => {
  test("links each OIDC provider with the return path", async () => {
    renderLogin(
      {
        providers: [
          { name: "okta", displayName: "Okta" },
          { name: "mock", displayName: "" },
        ],
        breakGlass: false,
      },
      "?returnTo=%2Fconsole%2Facme",
    );
    const okta = await screen.findByRole("link", { name: "Okta" });
    expect(okta.getAttribute("href")).toBe("/api/auth/login/okta?returnTo=%2Fconsole%2Facme");
    expect(screen.getByRole("link", { name: "mock" }).getAttribute("href")).toBe(
      "/api/auth/login/mock?returnTo=%2Fconsole%2Facme",
    );
    expect(screen.queryByLabelText("Password")).toBeNull();
  });

  test("reports a provider failure from the callback", async () => {
    renderLogin({ providers: [], breakGlass: false }, "?provider=okta");
    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("Sign-in failed at okta.");
    await screen.findByText("No sign-in methods available");
  });

  test("retries a failed provider load", async () => {
    renderLogin(new Error("backend unavailable"));
    await screen.findByText("Could not load sign-in providers");
    const result = await agent.act({
      steps: [{ ref: "Retry loading sign-in providers", action: "click" }],
    });
    expect(result.ok, result.error?.message).toBe(true);
    expect(api.auth.providers.list).toHaveBeenCalledTimes(2);
  });

  test("keeps provider discovery recoverable without redirecting on 401", async () => {
    window.history.replaceState(null, "", "/console/login?returnTo=%2Fconsole");
    const navigate = mock(() => {});
    spyOn(api.auth.providers, "list").mockImplementation(() =>
      Promise.reject(new UnauthorizedError()),
    );
    const client = createQueryClient({
      onUnauthorized: () => redirectToLogin(navigate),
      retryDelay: 0,
    });
    render(
      <QueryClientProvider client={client}>
        <LoginPage />
      </QueryClientProvider>,
    );

    await screen.findByText("Could not load sign-in providers");
    expect(navigate).not.toHaveBeenCalled();
    expect(api.auth.providers.list).toHaveBeenCalledTimes(1);
  });

  test("requires the break-glass password before submitting", async () => {
    const breakGlass = spyOn(api.auth, "breakGlass").mockImplementation(() => Promise.resolve());
    renderLogin({ providers: [], breakGlass: true });
    const submit = await screen.findByRole("button", { name: "Sign in" });

    fireEvent.click(submit);
    await screen.findByText("Enter the operator password.");
    expect(breakGlass).not.toHaveBeenCalled();
  });

  test("lets an agent fill the password without reading it back, and reports a rejection", async () => {
    const breakGlass = spyOn(api.auth, "breakGlass").mockImplementation(() =>
      Promise.reject(new Error("unauthorized")),
    );
    renderLogin({ providers: [], breakGlass: true });
    await screen.findByLabelText("Password");

    const labels = namedControls();
    for (const label of ["Password", "Sign in"]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(new Set(labels).size, "control names are unique").toBe(labels.length);

    const fill = await agent.act({
      steps: [{ ref: "Password", action: "setValue", args: [PASSWORD] }],
    });
    expect(fill.ok, fill.error?.message).toBe(true);
    expect(JSON.stringify(agent.snapshot())).not.toContain(PASSWORD);
    expect(JSON.stringify(fill)).not.toContain(PASSWORD);

    const submit = await agent.act({ steps: [{ ref: "Sign in", action: "click" }] });
    expect(submit.ok, submit.error?.message).toBe(true);
    await waitFor(() => expect(breakGlass).toHaveBeenCalledWith(PASSWORD));
    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toContain("Wrong password");
    expect(screen.getByRole("button", { name: "Sign in" }).hasAttribute("disabled")).toBe(false);
  });

  test("disables Sign in while the password is checked", async () => {
    spyOn(api.auth, "breakGlass").mockImplementation(() => new Promise<void>(() => {}));
    renderLogin({ providers: [], breakGlass: true });
    await screen.findByLabelText("Password");
    const fill = await agent.act({
      steps: [{ ref: "Password", action: "setValue", args: [PASSWORD] }],
    });
    expect(fill.ok, fill.error?.message).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Sign in" }).hasAttribute("disabled")).toBe(true),
    );
  });
});
