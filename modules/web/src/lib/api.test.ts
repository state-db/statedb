import { afterEach, describe, expect, mock, test } from "bun:test";

import {
  api,
  isLoginRedirectPending,
  redirectToLogin,
  resetLoginRedirectForTest,
  UnauthorizedError,
} from "@/lib/api";

// request() times out via window.setTimeout; bun:test runs with no DOM.
(globalThis as { window?: unknown }).window ??= globalThis;

const originalFetch = global.fetch;

afterEach(() => {
  global.fetch = originalFetch;
  resetLoginRedirectForTest();
  window.history.replaceState(null, "", "/console/acme/platform/prod");
});

function stubFetch(status: number, body = status === 200 ? "{}" : "") {
  let sentHeaders: Headers | undefined;
  global.fetch = ((_url: string, init?: RequestInit) => {
    sentHeaders = new Headers(init?.headers);
    return Promise.resolve(new Response(body, { status }));
  }) as typeof fetch;
  return () => sentHeaders;
}

describe("api request", () => {
  test("treats 499 the same as 401", async () => {
    stubFetch(499);
    let error: unknown;
    try {
      await api.user.get();
    } catch (caught) {
      error = caught;
    }
    expect(error).toBeInstanceOf(UnauthorizedError);
  });

  test("reports the message of a Pulumi-shaped error body", async () => {
    stubFetch(400, JSON.stringify({ code: 400, message: "workspace is not empty" }));
    let error: unknown;
    try {
      await api.user.get();
    } catch (caught) {
      error = caught;
    }
    expect((error as Error).message).toBe("workspace is not empty");
  });

  test("marks every request as a JavaScript fetch", async () => {
    const headers = stubFetch(200);
    await api.user.get();
    expect(headers()?.get("X-Requested-With")).toBe("XMLHttpRequest");
    expect(headers()?.get("X-StateDB-Console")).toBe("1");
  });
});

describe("redirectToLogin", () => {
  test("redirects once with returnTo and deduplicates concurrent calls", () => {
    window.history.replaceState(null, "", "/console/acme/platform/prod?tab=outputs");
    const navigate = mock(() => {});

    redirectToLogin(navigate);
    redirectToLogin(navigate);

    expect(navigate).toHaveBeenCalledTimes(1);
    expect(navigate).toHaveBeenCalledWith(
      "/console/login?returnTo=%2Fconsole%2Facme%2Fplatform%2Fprod%3Ftab%3Doutputs",
    );
  });

  test("does not redirect when already on the login route", () => {
    window.history.replaceState(null, "", "/console/login?returnTo=%2Fconsole");
    const navigate = mock(() => {});

    redirectToLogin(navigate);

    expect(navigate).not.toHaveBeenCalled();
    expect(isLoginRedirectPending()).toBe(false);
  });

  test("clears the redirect latch when restored from bfcache", () => {
    window.history.replaceState(null, "", "/console/acme/platform/prod");
    const navigate = mock(() => {});

    redirectToLogin(navigate);
    expect(isLoginRedirectPending()).toBe(true);
    expect(navigate).toHaveBeenCalledTimes(1);

    window.dispatchEvent(new window.PageTransitionEvent("pageshow", { persisted: true }));
    expect(isLoginRedirectPending()).toBe(false);

    redirectToLogin(navigate);
    expect(navigate).toHaveBeenCalledTimes(2);
  });
});
