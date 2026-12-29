import type { ToneVariant } from "@/components/sdk/controls";
import {
  maskConfig,
  sanitizeNestedSecrets,
  SECRET,
} from "@/components/run/run-values";
import { lastUpdateActorLabel } from "@/components/stack/stack-model";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import { type ChangeSummary, summarizeChanges } from "@/lib/change-counts";
import type {
  ActivityActor,
  RunChanges,
  RunDetail,
  RunEvent,
  RunOutputChange,
  RunPropertyChange,
  RunResourceChange,
  UpdateHistoryPage,
} from "@/lib/api";
import {
  jsonDiffLines as computeJsonDiffLines,
  type DiffOptions,
  type JsonDiffLine,
} from "@/lib/json-diff";

export { maskConfig, SECRET };

export type RunTab = "changes" | "log" | "configuration";
export type RunLocator = { version: number } | { previewId: string };
export type OperationFilter =
  | "all"
  | "create"
  | "update"
  | "delete"
  | "replace"
  | "refresh"
  | "same"
  | "other";

export type ResourceChange = {
  sequence: number;
  urn: string;
  op: string;
  type: string;
  name: string;
  detail: unknown;
};

export type ResourceDisplayRow = ResourceChange & {
  urn: string;
  parent: string;
  marker: string;
  status: string;
  info: string;
  done: boolean;
  failed: boolean;
  startTimestamp?: number;
  seconds?: number;
  diffs: string[];
};

export interface RunEventFeedState {
  events: RunEvent[];
  phase: "loading" | "streaming" | "ready" | "error";
  error: unknown;
}

export interface RunAttribution {
  title: "Actor" | "Git author" | "Execution";
  label: string;
  actor: ActivityActor | null;
}

export type RunSummaryCounts = ChangeSummary;

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

// Event payloads are untyped JSON from the CLI, so a field that is normally a
// string can arrive as an object or array. Coerce only primitives here.
export function asText(value: unknown, fallback = ""): string {
  return typeof value === "string"
    ? value
    : typeof value === "number" || typeof value === "boolean"
      ? String(value)
      : fallback;
}

function nonEmptyString(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function validateRunTab(value: unknown): RunTab | undefined {
  return value === "changes" || value === "log" || value === "configuration"
    ? value
    : undefined;
}

export function defaultRunTab(status: string): RunTab {
  return status === "succeeded" ? "changes" : "log";
}

export function runTitle(run: Pick<RunDetail, "kind" | "version" | "workspaceKind">): string {
  return workspaceKindRules(run.workspaceKind).runLabel(run.kind, run.version);
}

export function computeUniqueIdPrefixes(ids: string[], minLength = 8): Map<string, string> {
  const uniqueIds = Array.from(new Set(ids));
  const result = new Map<string, string>();
  for (const id of uniqueIds) {
    let length = Math.min(minLength, id.length);
    while (length < id.length) {
      const candidate = id.slice(0, length);
      const collides = uniqueIds.some((other) => other !== id && other.startsWith(candidate));
      if (!collides) break;
      length += 4;
    }
    result.set(id, id.slice(0, Math.min(length, id.length)));
  }
  return result;
}

export function resolveRunAttribution(
  run: RunDetail,
  history?: UpdateHistoryPage,
): RunAttribution {
  const actor = run.actor ?? history?.updates.find((item) => item.id === run.id)?.actor;
  if (actor) {
    return { title: "Actor", label: lastUpdateActorLabel(actor), actor };
  }
  const env = isRecord(run.metadata.environment) ? run.metadata.environment : {};
  const gitAuthor = nonEmptyString(env["git.author"]) ?? nonEmptyString(env["git.author.email"]);
  if (gitAuthor) {
    return { title: "Git author", label: gitAuthor, actor: null };
  }
  const execSource = nonEmptyString(env["exec.agent"]) ?? nonEmptyString(env["exec.kind"]);
  if (execSource) {
    return { title: "Execution", label: execSource, actor: null };
  }
  return { title: "Actor", label: "Unknown", actor: null };
}

export function resolveRunRuntimeInfo(run: RunDetail): {
  pulumiVersion: string | null;
  runtime: string | null;
} {
  const env = isRecord(run.metadata.environment) ? run.metadata.environment : {};
  return {
    pulumiVersion: nonEmptyString(run.pulumiVersion) ?? nonEmptyString(env["pulumi.version"]),
    runtime:
      nonEmptyString(run.runtime) ??
      nonEmptyString(env["runtime.name"]) ??
      nonEmptyString(env["exec.runtime"]),
  };
}

export function formatRunDuration(
  startedAt: string,
  endedAt: string | null,
  now = Date.now(),
): string {
  const seconds = Math.max(
    0,
    Math.floor(((endedAt ? new Date(endedAt).getTime() : now) - new Date(startedAt).getTime()) / 1000),
  );
  const minutes = Math.floor(seconds / 60);
  const rest = seconds % 60;
  return minutes ? `${minutes}m ${rest}s` : `${rest}s`;
}

export function displayRunDuration(
  run: Pick<RunDetail, "status" | "startedAt" | "endedAt">,
  now: number,
): string {
  if (run.status !== "in-progress" && !run.endedAt) return "—";
  return formatRunDuration(run.startedAt, run.endedAt, now);
}

export function formatSeconds(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  const rest = seconds % 60;
  return minutes > 0 ? `${minutes}m ${rest}s` : `${seconds}s`;
}

export function changeSummary(run: RunDetail): RunSummaryCounts {
  return (
    summarizeChanges(run.summary) ?? {
      created: 0,
      updated: 0,
      deleted: 0,
      replaced: 0,
      moved: 0,
      unchanged: 0,
      outputs: 0,
      imported: 0,
      forgotten: 0,
    }
  );
}

export function resolveRunSummary(run: RunDetail): {
  counts: RunSummaryCounts;
  label: string;
} {
  if (run.summary?.resourceChanges) {
    return {
      counts: changeSummary(run),
      label: run.changesTruncated ? "Resource totals · partial" : "Resource totals",
    };
  }
  const counts: RunSummaryCounts = {
    created: 0,
    updated: 0,
    deleted: 0,
    replaced: 0,
    moved: 0,
    unchanged: run.changes.unchanged.length,
    outputs: run.summary?.outputChanges ?? 0,
    imported: 0,
    forgotten: 0,
  };
  for (const item of run.changes.changed) {
    const category = canonicalOperationCategory(item.op);
    if (category === "create") counts.created += 1;
    else if (category === "update" || category === "refresh") counts.updated += 1;
    else if (category === "delete") counts.deleted += 1;
    else if (category === "replace") counts.replaced += 1;
    else if (item.op === "move") counts.moved += 1;
    else if (item.op === "import") counts.imported += 1;
    else if (item.op === "discard") counts.forgotten += 1;
  }
  const baseLabel = run.status === "in-progress" ? "Recorded so far" : "Recorded totals";
  return {
    counts,
    label: run.changesTruncated ? `${baseLabel} · partial` : baseLabel,
  };
}

/** The name a moved resource had before the move, after the URN's structural `::` delimiters. */
export function movedFromName(change: Pick<RunResourceChange, "movedFrom">): string | null {
  const urn = change.movedFrom;
  if (!urn) return null;
  const delimiters = urn.startsWith("urn:pulumi:") ? 3 : urn.startsWith("urn:tofu:") ? 2 : 0;
  let start = 0;
  for (let i = 0; i < delimiters && start >= 0; i += 1) {
    const at = urn.indexOf("::", start);
    start = at < 0 ? -1 : at + 2;
  }
  if (start < 0 || delimiters === 0) start = urn.lastIndexOf("::") + 2;
  const name = urn.slice(start);
  return name.length > 0 ? name : null;
}

export const DESTRUCTIVE_CALLOUT_LIMIT = 10;
const REPLACE_REASON_LIMIT = 3;

export interface DestructiveItem {
  change: RunResourceChange;
  verb: string;
  reasons: string[];
  moreReasons: number;
}

export interface DestructiveSummary {
  replaces: number;
  deletes: number;
  discards: number;
  stateful: number;
  items: DestructiveItem[];
  more: number;
}

/** The deletes and replacements the report's callout names: stateful, then delete, replace, forget. */
export function destructiveSummary(changed: RunResourceChange[]): DestructiveSummary | null {
  const discardVerb = "forget";
  const destructive: { change: RunResourceChange; verb: string }[] = [];
  for (const change of changed) {
    const category = canonicalOperationCategory(change.op);
    if (category === "delete" || category === "replace") destructive.push({ change, verb: category });
    else if (change.op === "discard") destructive.push({ change, verb: discardVerb });
  }
  if (destructive.length === 0) return null;
  const count = (verb: string) => destructive.filter((entry) => entry.verb === verb).length;
  const verbRank = (verb: string) => (verb === "delete" ? 0 : verb === "replace" ? 1 : 2);
  // A forget leaves the object in place, so only a delete or replace can lose a stateful one's data.
  const dataLoss = (entry: { change: RunResourceChange; verb: string }) =>
    entry.change.stateful && entry.verb !== discardVerb;
  const ordered = [...destructive].sort(
    (a, b) => Number(dataLoss(b)) - Number(dataLoss(a)) || verbRank(a.verb) - verbRank(b.verb),
  );
  const items = ordered.slice(0, DESTRUCTIVE_CALLOUT_LIMIT).map(({ change, verb }) => ({
    change,
    verb,
    reasons: change.replaceReasons.slice(0, REPLACE_REASON_LIMIT),
    moreReasons: Math.max(0, change.replaceReasons.length - REPLACE_REASON_LIMIT),
  }));
  return {
    replaces: count("replace"),
    deletes: count("delete"),
    discards: count(discardVerb),
    stateful: destructive.filter(dataLoss).length,
    items,
    more: destructive.length - items.length,
  };
}

export function formatDestructiveCounts(summary: DestructiveSummary): string {
  const parts: string[] = [];
  const add = (count: number, verb: string) => {
    if (count > 0) parts.push(`${count} ${verb}${count === 1 ? "" : "s"}`);
  };
  add(summary.replaces, "replace");
  add(summary.deletes, "delete");
  add(summary.discards, "forget");
  return parts.join(" · ");
}

export function canonicalOperationCategory(op: string): Exclude<OperationFilter, "all"> {
  if (op === "create") return "create";
  if (op === "update") return "update";
  if (op === "delete") return "delete";
  if (
    op === "replace" ||
    op === "create-replacement" ||
    op === "delete-replaced" ||
    op === "discard-replaced"
  ) {
    return "replace";
  }
  if (op === "refresh") return "refresh";
  if (op === "same") return "same";
  return "other";
}

export function operationTone(op: string): ToneVariant {
  const category = canonicalOperationCategory(op);
  if (category === "create") return "success";
  if (category === "delete") return "destructive";
  if (category === "update" || category === "refresh") return "warning";
  if (category === "replace") return "replace";
  return "muted";
}

export function countChangedOutputs(outputs: RunOutputChange[]): number {
  return outputs.filter((output) => output.kind !== "same").length;
}

export function formatSequenceToken(
  prefix: "R" | "E",
  sequence: number,
  width: number,
): string {
  return `${prefix}${String(Math.max(0, sequence)).padStart(Math.max(4, width), "0")}`;
}

export function sequenceTokenWidth(sequences: number[]): number {
  let max = 0;
  for (const seq of sequences) {
    if (seq > max) max = seq;
  }
  return Math.max(4, String(max).length);
}

// Strips both real ANSI escape sequences and Pulumi's internal colorization
// tokens (`<{%fg 3%}>`, `<{%reset%}>`, …) that the CLI embeds in event payloads.
export function stripAnsi(value: string): string {
  return value
    .replace(
      // eslint-disable-next-line no-control-regex -- ESC/CSI/BEL are the delimiters being stripped
      /[\u001B\u009B][[\]()#;?]*(?:(?:(?:[a-zA-Z\d]*(?:;[-a-zA-Z\d/#&.:=?%@~_]+)*)?\u0007)|(?:(?:\d{1,4}(?:[;:]\d{0,4})*)?[\dA-PR-TZcf-nq-uy=><~]))/g,
      "",
    )
    .replace(/<\{%.*?%\}>/g, "");
}

export function isDisplayableDiagnostic(event: RunEvent): boolean {
  if (event.kind === "error") return true;
  if (event.kind !== "diagnostic") return false;
  const body = isRecord(event.payload.diagnosticEvent) ? event.payload.diagnosticEvent : {};
  return body.ephemeral !== true && event.severity !== "debug";
}

export function isDisplayableMessage(event: RunEvent): boolean {
  return event.kind === "stdout" || isDisplayableDiagnostic(event);
}

export function formatEventLine(
  event: RunEvent,
  preview: boolean,
): { marker: string; text: string } | null {
  const envelope = event.payload[`${event.kind}Event`];
  const body = isRecord(envelope) ? envelope : {};
  if (typeof body.message === "string") {
    const prefix =
      event.kind === "diagnostic" && typeof body.prefix === "string" ? body.prefix : "";
    return {
      marker: event.kind === "diagnostic" ? "! " : "  ",
      text: stripAnsi(`${prefix}${body.message}`),
    };
  }
  if (event.kind === "error" && typeof body.error === "string") {
    return { marker: "!", text: stripAnsi(body.error) };
  }
  if (["resourcePre", "resOutputs", "resOpFailed"].includes(event.kind)) {
    const metadata = isRecord(body.metadata) ? body.metadata : {};
    const op = asText(metadata.op, "read");
    const urn = asText(metadata.urn);
    const parts = urn.split("::");
    const name = parts[parts.length - 1] || "resource";
    const type = asText(metadata.type, urnType(urn));
    if (op === "same" || isReadOperation(op)) return null;
    const phase = preview
      ? previewOperation(op)
      : event.kind === "resourcePre"
        ? operationVerb(op, false)
        : event.kind === "resOpFailed"
          ? `${operationVerb(op, false)} failed`
          : operationVerb(op, true);
    return {
      marker: event.kind === "resOpFailed" ? "!" : operationMarker(op),
      text: `${type} ${name} ${phase}`,
    };
  }
  if (event.kind === "prelude") return { marker: "›", text: "Preparing update" };
  if (event.kind === "summary") {
    const changes = isRecord(body.resourceChanges) ? body.resourceChanges : {};
    const counts = conceptualSummaryCounts(changes);
    const pieces = Object.entries(counts)
      .filter(([, count]) => count > 0)
      .map(([op, count]) => `${count} ${summaryLabel(op, count, preview)}`);
    if (!preview && typeof body.durationSeconds === "number") {
      pieces.push(formatSeconds(body.durationSeconds));
    }
    return {
      marker: "✓ ",
      text: [preview ? "Preview complete" : "Update complete", ...pieces].join(" · "),
    };
  }
  if (["cancel", "policyLoad"].includes(event.kind)) return null;
  return { marker: "·", text: friendlyKey(event.kind) };
}

export function mergeEvents(current: RunEvent[], incoming: RunEvent[]): RunEvent[] {
  return [
    ...new Map([...current, ...incoming].map((event) => [event.sequence, event])).values(),
  ].sort((a, b) => a.sequence - b.sequence);
}

export function resourceRows(
  events: RunEvent[],
  preview: boolean,
  changes: RunChanges,
): ResourceDisplayRow[] {
  const rows = new Map<string, ResourceDisplayRow>();
  const canonicalChanges = new Map(
    [...changes.changed, ...changes.unchanged, ...changes.activity].map((change) => [
      change.urn,
      change,
    ]),
  );
  const diagnostics = diagnosticCounts(events);
  for (const event of events) {
    if (!["resourcePre", "resOutputs", "resOpFailed"].includes(event.kind)) continue;
    const body = isRecord(event.payload[`${event.kind}Event`])
      ? (event.payload[`${event.kind}Event`] as Record<string, unknown>)
      : {};
    const metadata = isRecord(body.metadata) ? body.metadata : {};
    const rawOp = asText(metadata.op, "read");
    const type = asText(metadata.type, "unknown");
    const urn = asText(metadata.urn);
    const root = type === "pulumi:pulumi:Stack";
    if (!root && !diagnostics.has(urn) && (rawOp === "same" || isReadOperation(rawOp))) {
      continue;
    }
    const canonical = canonicalChanges.get(urn);
    const op = canonical?.op ?? rawOp;
    const current = rows.get(urn);
    const done = event.kind !== "resourcePre";
    const failed = event.kind === "resOpFailed";
    const state = isRecord(metadata.new)
      ? metadata.new
      : isRecord(metadata.old)
        ? metadata.old
        : {};
    const status =
      root && rawOp === "same"
        ? done
          ? "done"
          : "running"
        : preview
          ? previewOperation(op)
          : failed
            ? `${operationVerb(op, false)} failed`
            : operationVerb(op, done);
    const nameParts = urn.split("::");
    const rawTimestamp = event.payload.timestamp;
    const timestamp =
      typeof rawTimestamp === "number" && Number.isFinite(rawTimestamp)
        ? rawTimestamp
        : undefined;
    const startTimestamp = event.kind === "resourcePre" ? timestamp : current?.startTimestamp;
    const diffs = canonical?.properties.map((property) => property.path) ?? [];
    const seconds =
      done &&
      startTimestamp !== undefined &&
      timestamp !== undefined &&
      timestamp >= startTimestamp
        ? timestamp - startTimestamp
        : current?.seconds;
    rows.set(urn, {
      sequence: current?.sequence ?? event.sequence,
      urn,
      parent: asText(state.parent),
      op,
      marker: root && rawOp === "same" ? "  " : operationMarker(op),
      type,
      name: nameParts[nameParts.length - 1] || "resource",
      status,
      info: diagnosticInfo(diagnostics.get(urn)),
      done,
      failed,
      startTimestamp,
      seconds,
      diffs: diffs.length > 0 ? diffs : current?.diffs ?? [],
      detail: body,
    });
  }
  return [...rows.values()].sort((a, b) => a.sequence - b.sequence);
}

export function jsonDiffLines(
  properties: RunPropertyChange[],
  options?: DiffOptions,
): JsonDiffLine[] {
  return computeJsonDiffLines(
    properties.map((property) => ({
      path: property.path,
      oldValue: property.oldPresent ? sanitizeNestedSecrets(property.oldValue) : undefined,
      newValue: property.newPresent ? sanitizeNestedSecrets(property.newValue) : undefined,
    })),
    options,
  );
}

export function matchesResourceQuery(change: RunResourceChange, needle: string): boolean {
  if (!needle) return true;
  if (
    change.name.toLowerCase().includes(needle) ||
    change.type.toLowerCase().includes(needle) ||
    change.urn.toLowerCase().includes(needle)
  ) {
    return true;
  }
  return change.properties.some(
    (property) => !property.internal && property.path.toLowerCase().includes(needle),
  );
}

export function changesEmptyState({
  refresh,
  live,
  status,
  truncated,
  groups,
  changedOutputsCount,
  driftTool = "Pulumi",
}: {
  refresh: boolean;
  live: boolean;
  status: string;
  truncated: boolean;
  groups: RunChanges;
  changedOutputsCount: number;
  driftTool?: string;
}): { title: string; description: string } {
  if (live) {
    return refresh
      ? {
          title: "Checking for drift",
          description:
            "No state changes found yet. Refresh results will appear here as they arrive.",
        }
      : {
          title: "No changes yet",
          description:
            "No state changes have arrived yet. This view updates while the run is in progress.",
        };
  }
  if (
    refresh &&
    status === "succeeded" &&
    !truncated &&
    changedOutputsCount === 0 &&
    groups.activity.length === 0
  ) {
    // A clean Terraform drift check lists no unchanged resources.
    const checked =
      groups.unchanged.length > 0
        ? `checked ${resourceCount(groups.unchanged.length)} and found`
        : "found";
    return {
      title: "No drift detected",
      description: `${driftTool} ${checked} no state changes.`,
    };
  }
  if (truncated || status !== "succeeded") {
    const reason = truncated
      ? "The event stream was truncated before all changes could be derived."
      : `The run ended with status ${status} before recording resource state changes.`;
    return {
      title: "No state changes recorded",
      description: reason,
    };
  }
  if (groups.activity.length > 0 || groups.unchanged.length > 0) {
    const total = groups.activity.length + groups.unchanged.length;
    return {
      title: "No state changes",
      description: `${resourceCount(total)} ${total === 1 ? "was" : "were"} checked without a displayable state change.`,
    };
  }
  return {
    title: "No resource changes recorded",
    description: "This run did not record any resource changes.",
  };
}

export function formatChangeCounts(groups: RunChanges, live: boolean): string {
  const changes = `${groups.changed.length} ${groups.changed.length === 1 ? "state change" : "state changes"}${live ? " so far" : ""}`;
  const parts = [changes, `${groups.unchanged.length} unchanged`];
  if (groups.activity.length > 0) {
    parts.push(
      `${groups.activity.length} refresh ${groups.activity.length === 1 ? "visit" : "visits"}`,
    );
  }
  return parts.join(" · ");
}

export function propertyDetailLabel(propertyCount: number, hiddenInternal: number): string {
  if (propertyCount > 0) {
    return `${propertyCount} ${propertyCount === 1 ? "property" : "properties"}`;
  }
  if (hiddenInternal > 0) {
    return `${hiddenInternal} internal ${hiddenInternal === 1 ? "property" : "properties"} hidden`;
  }
  return "No property-level diff";
}

export function diagnosticUrn(event: RunEvent): string {
  if (event.kind === "stdout") return "";
  const body = isRecord(event.payload.diagnosticEvent) ? event.payload.diagnosticEvent : {};
  return asText(body.urn);
}

export function resourceDepth(row: ResourceDisplayRow, rows: ResourceDisplayRow[]): number {
  const byUrn = new Map(rows.map((candidate) => [candidate.urn, candidate]));
  let parent = row.parent;
  let depth = 0;
  while (parent && byUrn.has(parent) && depth < 8) {
    depth += 1;
    parent = byUrn.get(parent)?.parent ?? "";
  }
  return depth;
}

export function formatDiffKeys(diffs: string[]): string {
  const shown = diffs.slice(0, 4);
  const more = diffs.length - shown.length;
  return more > 0 ? `${shown.join(", ")}, +${more} more` : shown.join(", ");
}

export function pickEntries(
  values: Record<string, unknown>,
  keys: string[],
): Record<string, unknown> {
  return Object.fromEntries(keys.filter((key) => key in values).map((key) => [key, values[key]]));
}

export function friendlyKey(value: string): string {
  return value
    .replace(/^pulumi\./, "")
    .replace(/[._-]/g, " ")
    .replace(/([a-z])([A-Z])/g, "$1 $2")
    .replace(/^./, (letter) => letter.toUpperCase());
}

function resourceCount(count: number): string {
  return `${count} ${count === 1 ? "resource" : "resources"}`;
}

function urnType(urn: string): string {
  const parts = urn.split("::");
  const types = parts[parts.length - 2]?.split("$") ?? [];
  return types[types.length - 1] ?? "unknown";
}

function operationMarker(op: string): string {
  const markers: Record<string, string> = {
    same: "  ",
    create: "+ ",
    delete: "- ",
    update: "~ ",
    replace: "+-",
    "create-replacement": "++",
    "delete-replaced": "--",
    read: "> ",
    "read-replacement": ">>",
    refresh: "~ ",
    "read-discard": "< ",
    "discard-replaced": "<<",
    import: "= ",
    "import-replacement": "=>",
    move: "→ ",
  };
  return markers[op] ?? "› ";
}

function operationVerb(op: string, complete: boolean): string {
  const verbs: Record<string, [string, string]> = {
    create: ["creating", "created"],
    "create-replacement": ["creating replacement", "replacement created"],
    update: ["updating", "updated"],
    delete: ["deleting", "deleted"],
    "delete-replaced": ["deleting replaced resource", "replaced resource deleted"],
    replace: ["replacing", "replaced"],
    read: ["reading", "read"],
    refresh: ["refreshing", "refreshed"],
    import: ["importing", "imported"],
    discard: ["forgetting", "forgotten"],
    move: ["moving", "moved"],
    same: ["unchanged", "unchanged"],
  };
  return (verbs[op] ?? [op, op])[complete ? 1 : 0];
}

function previewOperation(op: string): string {
  const operations: Record<string, string> = {
    create: "create",
    update: "update",
    delete: "delete",
    replace: "replace",
    "create-replacement": "replace",
    "delete-replaced": "replace",
    read: "read",
    refresh: "refresh",
    import: "import",
    discard: "forget",
  };
  return operations[op] ?? op.split("-").join(" ");
}

function summaryLabel(op: string, count: number, preview: boolean): string {
  const labels: Record<string, string> = {
    create: "created",
    update: "updated",
    delete: "deleted",
    same: "unchanged",
    replace: "replaced",
    import: "imported",
    discard: "forgotten",
  };
  if (preview && op !== "same") return `to ${previewOperation(op)}`;
  const label = labels[op] ?? op.split("-").join(" ");
  return count === 1 && label.endsWith("s") ? label.slice(0, -1) : label;
}

function conceptualSummaryCounts(changes: Record<string, unknown>) {
  const counts = summarizeChanges({ resourceChanges: changes as Record<string, number> })!;
  return {
    create: counts.created,
    update: counts.updated,
    delete: counts.deleted,
    replace: counts.replaced,
    move: counts.moved,
    same: counts.unchanged,
    import: counts.imported,
    discard: counts.forgotten,
  };
}

function isReadOperation(op: string): boolean {
  return op === "read" || op.includes("read-");
}

function diagnosticCounts(events: RunEvent[]) {
  const counts = new Map<string, { errors: number; warnings: number; messages: number }>();
  for (const event of events) {
    if (!isDisplayableDiagnostic(event) || event.kind !== "diagnostic") continue;
    const body = isRecord(event.payload.diagnosticEvent) ? event.payload.diagnosticEvent : {};
    const urn = asText(body.urn);
    const count = counts.get(urn) ?? { errors: 0, warnings: 0, messages: 0 };
    if (event.severity === "error") count.errors += 1;
    else if (event.severity === "warning") count.warnings += 1;
    else count.messages += 1;
    counts.set(urn, count);
  }
  return counts;
}

function diagnosticInfo(count?: { errors: number; warnings: number; messages: number }): string {
  if (!count) return "";
  return [
    [count.errors, "error"],
    [count.warnings, "warning"],
    [count.messages, "message"],
  ]
    .filter(([value]) => Number(value) > 0)
    .map(([value, label]) => `${value} ${label}${value === 1 ? "" : "s"}`)
    .join(", ");
}

export function runSource(metadata: Record<string, unknown>) {
  const env = asRecord(metadata.environment);
  const number = nonEmptyString(env["ci.pr.number"]);
  const commit = [env["git.head"], env["ci.pr.headSHA"]]
    .map(nonEmptyString)
    .find((value) => value && /^[a-f0-9]{40}$/i.test(value));
  const branch = nonEmptyString(env["git.branch"]) ?? nonEmptyString(env["git.headName"]);
  return {
    pullRequest: number && /^[1-9][0-9]{0,18}$/.test(number) ? number : null,
    commit,
    branch: branch?.replace(/^refs\/heads\//, ""),
  };
}

export interface TerraformReview {
  /** The plan this apply applied, or the reviewed plan this merge plan was checked against. */
  planId: string | null;
  role: "verified" | "applied";
  /** Whether the merge plan made the same changes as the reviewed plan; null when not checked. */
  matches: boolean | null;
}

export function terraformReview(metadata: Record<string, unknown>): TerraformReview | null {
  const plan = asRecord(metadata.plan);
  const matches = typeof plan.matches === "boolean" ? plan.matches : null;
  if (typeof plan.applied === "string") {
    return { planId: plan.applied, role: "applied", matches };
  }
  if (typeof plan.verifies === "string" || matches !== null) {
    const planId = typeof plan.verifies === "string" ? plan.verifies : null;
    return { planId, role: "verified", matches };
  }
  return null;
}

function asRecord(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}
