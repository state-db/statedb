// Text formatting for the run log. Mirrors the Pulumi CLI progress display
// (pkg/backend/display: rows.go, progress.go, diff.go) so the console log reads
// like `pulumi up` output.

import type { ResourceDisplayRow } from "@/components/run/run-model";
import { isSecretConfig } from "@/components/run/run-values";
import type { RunPropertyChange } from "@/lib/api";
import { changeTotals } from "@/lib/change-counts";

export type OpTone = "create" | "update" | "delete" | "replace" | "read" | "same";

const RAW_PREFIX: Record<string, string> = {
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
};

export const OP_TONE_CLASS: Record<OpTone, string> = {
  create: "text-kelp-lit",
  update: "text-gold-lit",
  delete: "text-coral-lit",
  replace: "text-biolume",
  read: "text-(--tide-lit)",
  same: "text-mist",
};

export function opPrefix(op: string): string {
  return RAW_PREFIX[op] ?? "  ";
}

export function opTone(op: string): OpTone {
  switch (op) {
    case "create":
    case "create-replacement":
    case "import":
      return "create";
    case "update":
    case "refresh":
      return "update";
    case "delete":
    case "delete-replaced":
    case "read-discard":
    case "discard-replaced":
      return "delete";
    case "replace":
    case "import-replacement":
    case "read-replacement":
      return "replace";
    case "read":
      return "read";
    default:
      return "same";
  }
}

const SHOWS_DIFF = new Set(["update", "replace", "create-replacement", "delete-replaced", "refresh"]);

function topLevelKey(path: string): string {
  const match = /^[^.[]+/.exec(path);
  return match ? match[0] : path;
}

// `diff: +added,keys-deleted~updated`, using top-level property keys like the CLI.
export function shortDiff(op: string, properties: RunPropertyChange[]): string {
  if (!SHOWS_DIFF.has(op)) return "";
  const adds = new Set<string>();
  const deletes = new Set<string>();
  const updates = new Set<string>();
  for (const property of properties) {
    if (property.internal) continue;
    const key = topLevelKey(property.path);
    if (property.kind.startsWith("add")) adds.add(key);
    else if (property.kind.startsWith("delete")) deletes.add(key);
    else updates.add(key);
  }
  const part = (prefix: string, keys: Set<string>) =>
    keys.size > 0 ? prefix + [...keys].sort().join(",") : "";
  const body = part("+", adds) + part("-", deletes) + part("~", updates);
  return body ? `diff: ${body}` : "";
}

export function stepDuration(seconds: number): string {
  return seconds < 1 ? "(<1s)" : `(${Math.floor(seconds)}s)`;
}

// Status column text: empty for unchanged steps, `**…failed**` for failures,
// `(interrupted)` for steps that never finished in a terminal run.
export function stepStatus(
  row: ResourceDisplayRow,
  { live, preview, root }: { live: boolean; preview: boolean; root: boolean },
): string {
  if (row.op === "same" || (root && row.marker.trim() === "")) {
    return !row.done && live ? "running" : "";
  }
  if (row.failed) return `**${row.status}**`;
  if (!row.done) return live ? row.status : `${row.status} (interrupted)`;
  if (!preview && row.seconds !== undefined) return `${row.status} ${stepDuration(row.seconds)}`;
  return row.status;
}

export interface TreeEntry {
  row: ResourceDisplayRow;
  prefix: string;
}

// Orders rows parent-first and computes the `├─ ` / `└─ ` guides the CLI draws in
// the Type column. Top-level rows carry no guide.
export function treeOrder(rows: ResourceDisplayRow[]): TreeEntry[] {
  const known = new Set(rows.map((row) => row.urn));
  const children = new Map<string, ResourceDisplayRow[]>();
  const roots: ResourceDisplayRow[] = [];
  for (const row of rows) {
    if (row.parent && row.parent !== row.urn && known.has(row.parent)) {
      const list = children.get(row.parent);
      if (list) list.push(row);
      else children.set(row.parent, [row]);
    } else {
      roots.push(row);
    }
  }

  const out: TreeEntry[] = [];
  const seen = new Set<string>();
  const walk = (nodes: ResourceDisplayRow[], isRoot: boolean, indentation: string) => {
    nodes.forEach((row, index) => {
      if (seen.has(row.urn)) return;
      seen.add(row.urn);
      const last = index === nodes.length - 1;
      const prefix = isRoot ? indentation : indentation + (last ? "└─ " : "├─ ");
      const nested = isRoot ? indentation : indentation + (last ? "   " : "│  ");
      out.push({ row, prefix });
      walk(children.get(row.urn) ?? [], false, nested);
    });
  };
  walk(roots, true, "");
  for (const row of rows) {
    if (!seen.has(row.urn)) out.push({ row, prefix: "" });
  }
  return out;
}

function plural(count: number, noun: string): string {
  return `${count} ${noun}${count === 1 ? "" : "s"}`;
}

export function infoCounts(errors: number, warnings: number, messages: number): string[] {
  const parts: string[] = [];
  if (errors > 0) parts.push(plural(errors, "error"));
  if (warnings > 0) parts.push(plural(warnings, "warning"));
  if (messages > 0) parts.push(plural(messages, "message"));
  return parts;
}

// Property values as the CLI prints them: quoted strings, `<null>`, and
// unquoted, colon-aligned object keys. Secrets render as `[secret]`.
export function cliValue(value: unknown, indent = 0): string {
  if (isSecretConfig(value) || value === "[secret]") return "[secret]";
  if (value === null || value === undefined) return "<null>";
  if (typeof value === "string") return JSON.stringify(value);
  if (typeof value === "number" || typeof value === "boolean" || typeof value === "bigint") {
    return String(value);
  }
  if (typeof value !== "object") return "<unknown>";
  const pad = " ".repeat(indent + 4);
  const close = " ".repeat(indent);
  if (Array.isArray(value)) {
    if (value.length === 0) return "[]";
    const lines = value.map((item, i) => `${pad}[${i}]: ${cliValue(item, indent + 4)}`);
    return `[\n${lines.join("\n")}\n${close}]`;
  }
  const entries = Object.entries(value as Record<string, unknown>);
  if (entries.length === 0) return "{}";
  const width = Math.max(...entries.map(([key]) => key.length));
  const lines = entries.map(
    ([key, child]) => `${pad}${key.padEnd(width)}: ${cliValue(child, indent + 4)}`,
  );
  return `{\n${lines.join("\n")}\n${close}}`;
}

const SUMMARY_OPS = [
  "create",
  "update",
  "delete",
  "replace",
  "refresh",
  "import",
  "import-replacement",
  "discard",
];

const PAST_TENSE: Record<string, string> = {
  create: "created",
  update: "updated",
  delete: "deleted",
  replace: "replaced",
  refresh: "refreshed",
  import: "imported",
  "import-replacement": "imported",
  discard: "forgotten",
};

/** The console's word for an operation: a resource dropped from state is forgotten. */
export function opName(op: string): string {
  return op === "discard" ? "forget" : op;
}

export interface SummaryLine {
  prefix: string;
  text: string;
  op?: string;
  tone?: "error";
}

// The `Resources:` block and `Duration:` line printed after an update.
export function summaryBlock(
  resourceChanges: Record<string, unknown>,
  { preview, durationSeconds, errored }: { preview: boolean; durationSeconds?: number; errored: number },
): { lines: SummaryLine[]; duration: string | null } {
  const count = (op: string) => Number(resourceChanges[op] ?? 0) || 0;
  const replaceCount = changeTotals(resourceChanges).replace;

  const lines: SummaryLine[] = [];
  let changeCount = 0;
  let kinds = 0;
  for (const op of SUMMARY_OPS) {
    const c = op === "replace" ? replaceCount : count(op);
    if (c <= 0) continue;
    changeCount += c;
    kinds += 1;
    const description = preview ? `to ${opName(op)}` : PAST_TENSE[op];
    lines.push({ prefix: opPrefix(op), text: `${c} ${description}`, op });
  }

  const pieces: string[] = [];
  if (kinds >= 2) pieces.push(plural(changeCount, "change"));
  const same = count("same");
  if (same > 0) pieces.push(`${same} unchanged`);
  if (pieces.length > 0) lines.push({ prefix: "", text: pieces.join(". ") });
  if (errored > 0) lines.push({ prefix: "", text: `${errored} errored`, tone: "error" });

  const duration =
    !preview && durationSeconds !== undefined ? goDuration(Math.ceil(durationSeconds)) : null;
  return { lines, duration };
}

function goDuration(totalSeconds: number): string {
  if (totalSeconds <= 0) return "0s";
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  if (hours > 0) return `${hours}h${minutes}m${seconds}s`;
  if (minutes > 0) return `${minutes}m${seconds}s`;
  return `${seconds}s`;
}
