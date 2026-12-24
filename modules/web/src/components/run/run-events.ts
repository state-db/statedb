import {
  asText,
  canonicalOperationCategory,
  isDisplayableDiagnostic,
  isRecord,
  stripAnsi,
} from "@/components/run/run-model";
import type { RunDetail, RunEvent, RunResourceChange } from "@/lib/api";

export interface ResourceDiagnosticItem {
  sequence: number;
  severity: "error" | "warning" | "info";
  message: string;
}

export interface ResourceEventStatus {
  failed: boolean;
  inFlight: boolean;
  diagnostics: ResourceDiagnosticItem[];
}

export interface RunFailureSummary {
  name: string;
  op: string;
}

/** A step is in flight only while its run is: a finished plan emits starts and no completions. */
export function extractResourceEventStatuses(
  events: RunEvent[],
  live = true,
): Map<string, ResourceEventStatus> {
  const map = new Map<string, ResourceEventStatus>();
  const ensure = (urn: string): ResourceEventStatus => {
    const existing = map.get(urn);
    if (existing) return existing;
    const created: ResourceEventStatus = { failed: false, inFlight: false, diagnostics: [] };
    map.set(urn, created);
    return created;
  };

  for (const event of events) {
    if (
      event.kind === "resourcePre" ||
      event.kind === "resOutputs" ||
      event.kind === "resOpFailed"
    ) {
      const envelope = event.payload[`${event.kind}Event`];
      const body = isRecord(envelope) ? envelope : {};
      const metadata = isRecord(body.metadata) ? body.metadata : {};
      const urn = asText(metadata.urn);
      if (!urn) continue;
      const entry = ensure(urn);
      if (event.kind === "resourcePre") {
        entry.inFlight = live;
      } else if (event.kind === "resOpFailed") {
        entry.inFlight = false;
        entry.failed = true;
      } else {
        entry.inFlight = false;
      }
      continue;
    }

    if (isDisplayableDiagnostic(event) && event.kind === "diagnostic") {
      const body = isRecord(event.payload.diagnosticEvent) ? event.payload.diagnosticEvent : {};
      const urn = asText(body.urn);
      const rawMessage = typeof body.message === "string" ? body.message : "";
      if (!urn || !rawMessage.trim()) continue;
      const prefix = typeof body.prefix === "string" ? body.prefix : "";
      const severity =
        event.severity === "error"
          ? "error"
          : event.severity === "warning"
            ? "warning"
            : "info";
      const entry = ensure(urn);
      entry.diagnostics.push({
        sequence: event.sequence,
        severity,
        message: stripAnsi(`${prefix}${rawMessage}`).trim(),
      });
    }
  }

  return map;
}

export function sortChangedResources(
  changed: RunResourceChange[],
  eventStatuses: Map<string, ResourceEventStatus>,
): RunResourceChange[] {
  const rank = (change: RunResourceChange): number => {
    const status = eventStatuses.get(change.urn);
    if (status?.failed) return 0;
    if (status?.inFlight) return 1;
    const cat = canonicalOperationCategory(change.op);
    if (cat === "replace") return 2;
    if (cat === "delete") return 3;
    if (cat === "update" || cat === "refresh") return 4;
    if (cat === "create") return 5;
    return 6;
  };
  return [...changed].sort((a, b) => rank(a) - rank(b) || a.sequence - b.sequence);
}

export function runFailureSummary(
  run: RunDetail,
  eventStatuses: Map<string, ResourceEventStatus>,
): RunFailureSummary | null {
  if (run.status !== "failed") return null;
  const failedUrns = [...eventStatuses.entries()]
    .filter(([, status]) => status.failed)
    .map(([urn]) => urn);
  const failedChange = run.changes.changed.find((change) => failedUrns.includes(change.urn));
  if (failedChange) {
    return {
      name: failedChange.name,
      op: canonicalOperationCategory(failedChange.op),
    };
  }
  if (failedUrns[0]) {
    const parts = failedUrns[0].split("::");
    return {
      name: parts[parts.length - 1] || "resource",
      op: "update",
    };
  }
  return null;
}
