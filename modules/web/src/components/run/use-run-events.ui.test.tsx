import { afterEach, describe, expect, mock, test } from "bun:test";
import { cleanup, render, screen, waitFor } from "@testing-library/react";

import { useRunEvents, type RunEventsFetcher } from "@/components/run/use-run-events";
import { UnauthorizedError } from "@/lib/api";

afterEach(() => {
  cleanup();
});

function Probe({
  status = "in-progress",
  fetchEvents,
  onUnauthorized,
  pollIntervalMs = 20,
}: {
  status?: string;
  fetchEvents: RunEventsFetcher;
  onUnauthorized: () => void;
  pollIntervalMs?: number;
}) {
  const { phase, error } = useRunEvents({
    org: "acme",
    project: "platform",
    stack: "prod",
    runId: "run-1",
    status,
    fetchEvents,
    pollIntervalMs,
    onUnauthorized,
  });
  return (
    <div>
      <span data-testid="phase">{phase}</span>
      <span data-testid="error">{error instanceof Error ? error.message : ""}</span>
    </div>
  );
}

describe("useRunEvents", () => {
  test("redirects to login and stops polling on UnauthorizedError", async () => {
    const onUnauthorized = mock(() => {});
    const fetchEvents = mock<RunEventsFetcher>(() => Promise.reject(new UnauthorizedError()));

    render(<Probe fetchEvents={fetchEvents} onUnauthorized={onUnauthorized} pollIntervalMs={15} />);

    await waitFor(() => {
      expect(onUnauthorized).toHaveBeenCalledTimes(1);
    });
    expect(screen.getByTestId("phase").textContent).toBe("loading");
    expect(screen.getByTestId("error").textContent).toBe("");

    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(fetchEvents).toHaveBeenCalledTimes(1);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });

  test("surfaces non-auth errors without redirecting", async () => {
    const onUnauthorized = mock(() => {});
    const fetchEvents = mock<RunEventsFetcher>(() => Promise.reject(new Error("events failed")));

    render(
      <Probe
        status="succeeded"
        fetchEvents={fetchEvents}
        onUnauthorized={onUnauthorized}
      />,
    );

    await waitFor(() => {
      expect(screen.getByTestId("phase").textContent).toBe("error");
    });
    expect(screen.getByTestId("error").textContent).toBe("events failed");
    expect(onUnauthorized).not.toHaveBeenCalled();
  });
});
