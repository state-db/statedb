import { MutationCache, QueryCache, QueryClient } from "@tanstack/react-query";

import { NotFoundError, redirectToLogin, UnauthorizedError } from "@/lib/api";

export function shouldRetryQuery(failureCount: number, error: unknown): boolean {
  if (error instanceof UnauthorizedError || error instanceof NotFoundError) {
    return false;
  }
  return failureCount < 2;
}

export function createQueryClient({
  onUnauthorized = redirectToLogin,
  retryDelay,
}: {
  onUnauthorized?: () => void;
  retryDelay?: number | ((failureCount: number, error: Error) => number);
} = {}): QueryClient {
  const handleError = (error: unknown) => {
    if (error instanceof UnauthorizedError) {
      onUnauthorized();
    }
  };

  return new QueryClient({
    queryCache: new QueryCache({ onError: handleError }),
    mutationCache: new MutationCache({ onError: handleError }),
    defaultOptions: {
      queries: {
        retry: shouldRetryQuery,
        ...(retryDelay !== undefined ? { retryDelay } : {}),
      },
    },
  });
}

export const queryClient = createQueryClient();
