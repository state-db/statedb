import { MutationCache, QueryCache, QueryClient } from "@tanstack/react-query";
import { toast } from "@ui-sdk/react/toast";

import { NotFoundError, redirectToLogin, UnauthorizedError } from "@/lib/api";

declare module "@tanstack/react-query" {
  interface Register {
    mutationMeta: {
      /** Title for toast.error on failure, or `true` to toast `error.message` directly. */
      errorToast?: string | true;
      fallbackError?: string;
    };
  }
}

export function shouldRetryQuery(failureCount: number, error: unknown): boolean {
  if (error instanceof UnauthorizedError || error instanceof NotFoundError) {
    return false;
  }
  return failureCount < 2;
}

export function createQueryClient({
  onUnauthorized = redirectToLogin,
  retry = shouldRetryQuery,
  retryDelay,
}: {
  onUnauthorized?: () => void;
  retry?: boolean | ((failureCount: number, error: Error) => boolean);
  retryDelay?: number | ((failureCount: number, error: Error) => number);
} = {}): QueryClient {
  return new QueryClient({
    queryCache: new QueryCache({
      onError: (error) => {
        if (error instanceof UnauthorizedError) {
          onUnauthorized();
        }
      },
    }),
    mutationCache: new MutationCache({
      onError: (error, _variables, _context, mutation) => {
        if (error instanceof UnauthorizedError) {
          onUnauthorized();
          return;
        }
        const meta = mutation.meta;
        if (!meta?.errorToast) {
          return;
        }
        const message =
          error instanceof Error && error.message
            ? error.message
            : (meta.fallbackError ?? "Request failed");
        if (meta.errorToast === true) {
          toast.error(message);
        } else {
          toast.error(meta.errorToast, { description: message });
        }
      },
    }),
    defaultOptions: {
      queries: {
        retry,
        ...(retryDelay !== undefined ? { retryDelay } : {}),
      },
    },
  });
}

export const queryClient = createQueryClient();
