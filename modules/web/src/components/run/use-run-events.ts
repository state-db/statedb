import { useCallback, useEffect, useRef, useState } from "react";

import { mergeEvents, type RunEventFeedState } from "@/components/run/run-model";
import { api, redirectToLogin, UnauthorizedError, type RunEvent } from "@/lib/api";

export type RunEventsFetcher = typeof api.workspaces.runEvents;

export function useRunEvents({
  org,
  project,
  stack,
  runId,
  status,
  fetchEvents = api.workspaces.runEvents,
  pollIntervalMs = 3_000,
  onUnauthorized = redirectToLogin,
}: {
  org: string;
  project: string;
  stack: string;
  runId: string;
  status: string;
  fetchEvents?: RunEventsFetcher;
  pollIntervalMs?: number;
  onUnauthorized?: () => void;
}): RunEventFeedState & { retry: () => void } {
  const [events, setEvents] = useState<RunEvent[]>([]);
  const [phase, setPhase] = useState<RunEventFeedState["phase"]>("loading");
  const [error, setError] = useState<unknown>(null);

  const cursorRef = useRef(-1);
  const inFlightRef = useRef(false);
  const pendingDrainRef = useRef(false);
  const statusRef = useRef(status);
  const controllerRef = useRef<AbortController | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    statusRef.current = status;
  }, [status]);

  const drain = useCallback(async () => {
    const controller = controllerRef.current;
    if (!controller || controller.signal.aborted) return;
    if (inFlightRef.current) {
      pendingDrainRef.current = true;
      return;
    }

    inFlightRef.current = true;
    try {
      do {
        pendingDrainRef.current = false;
        let nextAfter: number | null = cursorRef.current;
        do {
          const page = await fetchEvents(
            org,
            project,
            stack,
            runId,
            nextAfter,
            controller.signal,
          );
          if (controller.signal.aborted || !mountedRef.current) return;
          if (page.events.length > 0) {
            setEvents((current) => mergeEvents(current, page.events));
            const lastSequence = page.events[page.events.length - 1]?.sequence;
            if (typeof lastSequence === "number" && lastSequence > cursorRef.current) {
              cursorRef.current = lastSequence;
            }
          }
          nextAfter = page.nextAfter;
        } while (nextAfter !== null);

        if (!controller.signal.aborted && mountedRef.current) {
          setError(null);
          setPhase(statusRef.current === "in-progress" ? "streaming" : "ready");
        }
      } while (pendingDrainRef.current && !controller.signal.aborted && mountedRef.current);
    } catch (err) {
      pendingDrainRef.current = false;
      if (!controller.signal.aborted && mountedRef.current) {
        if (err instanceof UnauthorizedError) {
          controller.abort();
          onUnauthorized();
          return;
        }
        setError(err);
        setPhase("error");
      }
    } finally {
      inFlightRef.current = false;
    }
  }, [fetchEvents, onUnauthorized, org, project, runId, stack]);

  useEffect(() => {
    mountedRef.current = true;
    const controller = new AbortController();
    controllerRef.current = controller;
    cursorRef.current = -1;
    inFlightRef.current = false;
    pendingDrainRef.current = false;

    return () => {
      mountedRef.current = false;
      controller.abort();
      controllerRef.current = null;
    };
  }, [org, project, stack, runId]);

  useEffect(() => {
    statusRef.current = status;
    void drain();
    if (status !== "in-progress") return;
    const interval = window.setInterval(() => {
      void drain();
    }, pollIntervalMs);
    return () => {
      window.clearInterval(interval);
    };
  }, [drain, pollIntervalMs, status]);

  const retry = useCallback(() => {
    void drain();
  }, [drain]);

  return { events, phase, error, retry };
}
