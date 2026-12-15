import { afterEach, describe, expect, mock, test } from "bun:test";

import {
  NotFoundError,
  redirectToLogin,
  resetLoginRedirectForTest,
  UnauthorizedError,
} from "@/lib/api";
import { createQueryClient, shouldRetryQuery } from "@/lib/query-client";

afterEach(() => {
  resetLoginRedirectForTest();
  window.history.replaceState(null, "", "/console/acme/platform/prod");
});

async function catchError(promise: Promise<unknown>): Promise<unknown> {
  try {
    await promise;
  } catch (error) {
    return error;
  }
  throw new Error("expected promise to reject");
}

describe("shouldRetryQuery", () => {
  test("never retries UnauthorizedError or NotFoundError", () => {
    expect(shouldRetryQuery(0, new UnauthorizedError())).toBe(false);
    expect(shouldRetryQuery(1, new UnauthorizedError())).toBe(false);
    expect(shouldRetryQuery(0, new NotFoundError())).toBe(false);
    expect(shouldRetryQuery(1, new NotFoundError())).toBe(false);
  });

  test("retries transient errors up to twice", () => {
    const error = new Error("upstream timeout");
    expect(shouldRetryQuery(0, error)).toBe(true);
    expect(shouldRetryQuery(1, error)).toBe(true);
    expect(shouldRetryQuery(2, error)).toBe(false);
  });
});

describe("createQueryClient", () => {
  test("redirects without retrying when a query throws UnauthorizedError", async () => {
    const onUnauthorized = mock(() => {});
    const queryFn = mock(() => Promise.reject(new UnauthorizedError()));
    const client = createQueryClient({ onUnauthorized, retryDelay: 0 });

    const error = await catchError(
      client.fetchQuery({ queryKey: ["auth-query"], queryFn }),
    );

    expect(error).toBeInstanceOf(UnauthorizedError);
    expect(queryFn).toHaveBeenCalledTimes(1);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });

  test("does not retry or redirect when a query throws NotFoundError", async () => {
    const onUnauthorized = mock(() => {});
    const queryFn = mock(() => Promise.reject(new NotFoundError()));
    const client = createQueryClient({ onUnauthorized, retryDelay: 0 });

    const error = await catchError(
      client.fetchQuery({ queryKey: ["missing-query"], queryFn }),
    );

    expect(error).toBeInstanceOf(NotFoundError);
    expect(queryFn).toHaveBeenCalledTimes(1);
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  test("retries transient query errors twice without redirecting", async () => {
    const onUnauthorized = mock(() => {});
    const queryFn = mock(() => Promise.reject(new Error("temporary failure")));
    const client = createQueryClient({ onUnauthorized, retryDelay: 0 });

    const error = await catchError(
      client.fetchQuery({ queryKey: ["transient-query"], queryFn }),
    );

    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe("temporary failure");
    expect(queryFn).toHaveBeenCalledTimes(3);
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  test("redirects when a mutation throws UnauthorizedError", async () => {
    const onUnauthorized = mock(() => {});
    const mutationFn = mock(() => Promise.reject(new UnauthorizedError()));
    const client = createQueryClient({ onUnauthorized, retryDelay: 0 });
    const mutation = client.getMutationCache().build(client, { mutationFn });

    const error = await catchError(mutation.execute(undefined));

    expect(error).toBeInstanceOf(UnauthorizedError);
    expect(mutationFn).toHaveBeenCalledTimes(1);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });

  test("does not redirect when a mutation throws a non-auth error", async () => {
    const onUnauthorized = mock(() => {});
    const mutationFn = mock(() => Promise.reject(new Error("conflict")));
    const client = createQueryClient({ onUnauthorized, retryDelay: 0 });
    const mutation = client.getMutationCache().build(client, { mutationFn });

    const error = await catchError(mutation.execute(undefined));

    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toBe("conflict");
    expect(mutationFn).toHaveBeenCalledTimes(1);
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  test("deduplicates login redirects across concurrent query and mutation 401s", async () => {
    const navigate = mock(() => {});
    const client = createQueryClient({
      onUnauthorized: () => redirectToLogin(navigate),
      retryDelay: 0,
    });
    const mutation = client.getMutationCache().build(client, {
      mutationFn: () => Promise.reject(new UnauthorizedError()),
    });

    await Promise.all([
      catchError(client.fetchQuery({ queryKey: ["q1"], queryFn: () => Promise.reject(new UnauthorizedError()) })),
      catchError(client.fetchQuery({ queryKey: ["q2"], queryFn: () => Promise.reject(new UnauthorizedError()) })),
      catchError(mutation.execute(undefined)),
    ]);

    expect(navigate).toHaveBeenCalledTimes(1);
  });
});
