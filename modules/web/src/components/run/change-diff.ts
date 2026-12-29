import { canonicalOperationCategory, isRecord } from "@/components/run/run-model";
import { isSecretConfig, SECRET } from "@/components/run/run-values";
import { isInternalPropertyKey } from "@/components/stack/stack-model";
import type { RunOutputChange, RunPropertyChange } from "@/lib/api";
import {
  decodeJsonContainer,
  deepEqual,
  diffValue,
  lcsEditScript,
  type ValueDiff,
} from "@/lib/json-diff";

const SHORT_SCALAR_MAX = 48;
const LINE_FOLD_MIN = 4;

export interface DiffLine {
  sign: "-" | "+" | " ";
  depth: number;
  text: string;
  fold?: true;
  secret?: true;
}

type DiffAction = "added" | "removed" | "changed";

export type PropertyView =
  | {
      kind: "secret";
      action: DiffAction;
      forcesReplacement: boolean;
    }
  | {
      kind: "unrecorded";
      action: DiffAction;
      forcesReplacement: boolean;
    }
  | {
      kind: "inline";
      action: "add" | "remove" | "update";
      oldText?: string;
      newText?: string;
      forcesReplacement: boolean;
    }
  | {
      kind: "lines";
      lines: DiffLine[];
      hint?: string;
      forcesReplacement: boolean;
    }
  | {
      kind: "formatting";
      hint?: string;
      forcesReplacement: boolean;
    }
  | {
      kind: "plain";
      mode: "create" | "delete";
      block: boolean;
      text: string;
      hint?: string;
      forcesReplacement: boolean;
    };

export interface ClassifiedProperty {
  property: RunPropertyChange;
  view: PropertyView;
}

function sanitizePreservingSecrets(value: unknown): unknown {
  if (isSecretConfig(value)) return SECRET;
  if (Array.isArray(value)) return value.map(sanitizePreservingSecrets);
  if (isRecord(value)) {
    return Object.fromEntries(
      Object.entries(value).map(([key, child]) => [key, sanitizePreservingSecrets(child)]),
    );
  }
  return value;
}

export function stripInternalKeys(value: unknown): { value: unknown; dropped: number } {
  if (Array.isArray(value)) {
    let dropped = 0;
    const next = value.map((item) => {
      const stripped = stripInternalKeys(item);
      dropped += stripped.dropped;
      return stripped.value;
    });
    return { value: next, dropped };
  }
  if (isRecord(value)) {
    let dropped = 0;
    const entries: [string, unknown][] = [];
    for (const [key, child] of Object.entries(value)) {
      if (isInternalPropertyKey(key)) {
        dropped += 1;
        continue;
      }
      const stripped = stripInternalKeys(child);
      dropped += stripped.dropped;
      entries.push([key, stripped.value]);
    }
    return { value: Object.fromEntries(entries), dropped };
  }
  return { value, dropped: 0 };
}

function countDifferingInternalKeys(oldValue: unknown, newValue: unknown): number {
  if (Array.isArray(oldValue) && Array.isArray(newValue)) {
    let count = 0;
    const len = Math.max(oldValue.length, newValue.length);
    for (let i = 0; i < len; i++) {
      count += countDifferingInternalKeys(oldValue[i], newValue[i]);
    }
    return count;
  }
  if (Array.isArray(oldValue)) {
    return oldValue.reduce<number>((sum, item) => sum + countDifferingInternalKeys(item, undefined), 0);
  }
  if (Array.isArray(newValue)) {
    return newValue.reduce<number>((sum, item) => sum + countDifferingInternalKeys(undefined, item), 0);
  }
  if (isRecord(oldValue) || isRecord(newValue)) {
    const oldRec = isRecord(oldValue) ? oldValue : {};
    const newRec = isRecord(newValue) ? newValue : {};
    const keys = new Set([...Object.keys(oldRec), ...Object.keys(newRec)]);
    let count = 0;
    for (const key of keys) {
      const a = Object.prototype.hasOwnProperty.call(oldRec, key) ? oldRec[key] : undefined;
      const b = Object.prototype.hasOwnProperty.call(newRec, key) ? newRec[key] : undefined;
      if (isInternalPropertyKey(key)) {
        if (!deepEqual(a, b)) count += 1;
      } else {
        count += countDifferingInternalKeys(a, b);
      }
    }
    return count;
  }
  return 0;
}

export function countPropertyInternalDiffs(property: RunPropertyChange): number {
  if (property.internal) return 1;
  const oldVal = property.oldPresent ? sanitizePreservingSecrets(property.oldValue) : undefined;
  const newVal = property.newPresent ? sanitizePreservingSecrets(property.newValue) : undefined;
  return countDifferingInternalKeys(oldVal, newVal);
}

export function isPropertyVisible(
  property: RunPropertyChange,
  showInternal: boolean,
): boolean {
  if (showInternal) return true;
  if (property.internal) return false;
  const oldVal = property.oldPresent ? sanitizePreservingSecrets(property.oldValue) : undefined;
  const newVal = property.newPresent ? sanitizePreservingSecrets(property.newValue) : undefined;
  const oldStripped = stripInternalKeys(oldVal);
  const newStripped = stripInternalKeys(newVal);
  if (
    (oldStripped.dropped > 0 || newStripped.dropped > 0) &&
    property.oldPresent &&
    property.newPresent &&
    deepEqual(oldStripped.value, newStripped.value)
  ) {
    return false;
  }
  return true;
}

export function isScalarValue(value: unknown): boolean {
  return (
    value === undefined ||
    value === null ||
    typeof value === "boolean" ||
    typeof value === "number" ||
    typeof value === "string"
  );
}

export function formatScalarLiteral(value: unknown): string {
  if (value === SECRET) return "[secret]";
  if (value === null) return "null";
  if (value === undefined) return "undefined";
  if (typeof value === "string") return JSON.stringify(value);
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  return JSON.stringify(value);
}

function isShortPlainScalar(value: unknown): boolean {
  if (value === undefined) return true;
  if (value === SECRET) return false;
  if (!isScalarValue(value)) return false;
  if (typeof value === "string") {
    if (value.includes("\n")) return false;
    if (decodeJsonContainer(value).ok) return false;
  }
  return formatScalarLiteral(value).length <= SHORT_SCALAR_MAX;
}

function valueKindLabel(value: unknown): string {
  if (value === null) return "null";
  if (Array.isArray(value)) return "array";
  if (typeof value === "string") {
    return decodeJsonContainer(value).ok ? "JSON" : "text";
  }
  if (typeof value === "object") return "object";
  return typeof value;
}

function isTypeMismatch(oldValue: unknown, newValue: unknown): boolean {
  if (oldValue === undefined || newValue === undefined) return false;
  if (oldValue === null || newValue === null) return false;
  if (Array.isArray(oldValue) !== Array.isArray(newValue)) return true;
  if (typeof oldValue !== typeof newValue) return true;
  if (typeof oldValue === "string" && typeof newValue === "string") {
    return decodeJsonContainer(oldValue).ok !== decodeJsonContainer(newValue).ok;
  }
  return false;
}

export function prettyLines(value: unknown, decodeString = true): string[] {
  if (value === SECRET) return ["[secret]"];
  if (decodeString && typeof value === "string") {
    const decoded = decodeJsonContainer(value);
    if (decoded.ok) {
      return prettyLines(decoded.value, false);
    }
  }
  if (isScalarValue(value)) {
    return [formatScalarLiteral(value)];
  }
  const lines: string[] = [];
  formatPrettyJson(value, 0, "", lines);
  return lines;
}

function formatPrettyJson(
  value: unknown,
  indent: number,
  prefix: string,
  out: string[],
  trailing = "",
): void {
  const pad = "  ".repeat(indent);
  if (value === SECRET) {
    out.push(`${pad}${prefix}[secret]${trailing}`);
    return;
  }
  if (isScalarValue(value)) {
    out.push(`${pad}${prefix}${formatScalarLiteral(value)}${trailing}`);
    return;
  }
  if (Array.isArray(value)) {
    if (value.length === 0) {
      out.push(`${pad}${prefix}[]${trailing}`);
      return;
    }
    out.push(`${pad}${prefix}[`);
    value.forEach((item, index) => {
      const comma = index < value.length - 1 ? "," : "";
      formatPrettyJson(item, indent + 1, "", out, comma);
    });
    out.push(`${pad}]${trailing}`);
    return;
  }
  if (isRecord(value)) {
    const entries = Object.entries(value);
    if (entries.length === 0) {
      out.push(`${pad}${prefix}{}${trailing}`);
      return;
    }
    out.push(`${pad}${prefix}{`);
    entries.forEach(([key, child], index) => {
      const comma = index < entries.length - 1 ? "," : "";
      formatPrettyJson(child, indent + 1, `${JSON.stringify(key)}: `, out, comma);
    });
    out.push(`${pad}}${trailing}`);
  }
}

export function lineDiff(oldText: string, newText: string, depth = 0): DiffLine[] {
  const oldLines = oldText.split("\n");
  const newLines = newText.split("\n");
  if (oldLines.length === 1 && newLines.length === 1) {
    return [
      { sign: "-", depth, text: JSON.stringify(oldText) },
      { sign: "+", depth, text: JSON.stringify(newText) },
    ];
  }
  const script = lcsEditScript(oldLines, newLines);
  const out: DiffLine[] = [];
  let sameRun: string[] = [];

  const flushSame = () => {
    if (sameRun.length >= LINE_FOLD_MIN) {
      out.push({
        sign: " ",
        depth,
        text: `… ${sameRun.length} unchanged lines`,
        fold: true,
      });
    } else {
      for (const line of sameRun) {
        out.push({ sign: " ", depth, text: line });
      }
    }
    sameRun = [];
  };

  for (const op of script) {
    if (op.type === "same") {
      sameRun.push(newLines[op.newIndex]);
    } else {
      flushSame();
      if (op.type === "delete") {
        out.push({ sign: "-", depth, text: oldLines[op.oldIndex] });
      } else {
        out.push({ sign: "+", depth, text: newLines[op.newIndex] });
      }
    }
  }
  flushSame();
  return out;
}

function appendSignedValue(
  value: unknown,
  keyLabel: string | null,
  sign: "-" | "+",
  depth: number,
  out: DiffLine[],
  decodeString: boolean,
): void {
  const prefix = keyLabel !== null ? `${keyLabel}: ` : "";
  if (value === SECRET) {
    out.push({ sign, depth, text: `${prefix}[secret]`, secret: true });
    return;
  }
  if (decodeString && typeof value === "string") {
    const decoded = decodeJsonContainer(value);
    if (decoded.ok) {
      const rendered = prettyLines(decoded.value, false);
      if (keyLabel !== null && rendered.length > 1) {
        out.push({ sign, depth, text: `${keyLabel}: ${rendered[0]}` });
        for (let i = 1; i < rendered.length; i++) {
          out.push({ sign, depth, text: rendered[i] });
        }
        return;
      }
      for (const line of rendered) {
        out.push({ sign, depth, text: `${prefix}${line}` });
      }
      return;
    }
  }
  if (isScalarValue(value)) {
    if (typeof value === "string" && value.includes("\n")) {
      if (keyLabel !== null) {
        out.push({ sign, depth, text: `${keyLabel}:` });
        for (const line of value.split("\n")) {
          out.push({ sign, depth: depth + 1, text: line });
        }
      } else {
        for (const line of value.split("\n")) {
          out.push({ sign, depth, text: line });
        }
      }
      return;
    }
    out.push({ sign, depth, text: `${prefix}${formatScalarLiteral(value)}` });
    return;
  }
  if (Array.isArray(value)) {
    if (value.length === 0) {
      out.push({ sign, depth, text: `${prefix}[]` });
      return;
    }
    if (keyLabel !== null) {
      out.push({ sign, depth, text: `${keyLabel}:` });
      value.forEach((item, index) => {
        appendSignedValue(item, `[${index}]`, sign, depth + 1, out, decodeString);
      });
    } else {
      value.forEach((item, index) => {
        appendSignedValue(item, `[${index}]`, sign, depth, out, decodeString);
      });
    }
    return;
  }
  if (isRecord(value)) {
    const entries = Object.entries(value);
    if (entries.length === 0) {
      out.push({ sign, depth, text: `${prefix}{}` });
      return;
    }
    if (keyLabel !== null) {
      out.push({ sign, depth, text: `${keyLabel}:` });
      for (const [childKey, childVal] of entries) {
        appendSignedValue(childVal, childKey, sign, depth + 1, out, decodeString);
      }
    } else {
      for (const [childKey, childVal] of entries) {
        appendSignedValue(childVal, childKey, sign, depth, out, decodeString);
      }
    }
  }
}

export function buildDiffLines(
  diff: ValueDiff,
  depth = 0,
  keyLabel: string | null = null,
  decodeString = true,
): DiffLine[] {
  const out: DiffLine[] = [];
  flattenValueDiff(diff, depth, keyLabel, decodeString, out);
  return out;
}

function flattenValueDiff(
  diff: ValueDiff,
  depth: number,
  keyLabel: string | null,
  decodeString: boolean,
  out: DiffLine[],
): void {
  if (diff.op === "add") {
    appendSignedValue(diff.value, keyLabel, "+", depth, out, decodeString);
    return;
  }
  if (diff.op === "delete") {
    appendSignedValue(diff.value, keyLabel, "-", depth, out, decodeString);
    return;
  }
  if (diff.op === "same") {
    const prefix = keyLabel !== null ? `${keyLabel}: ` : "";
    if (diff.value === SECRET) {
      out.push({ sign: " ", depth, text: `${prefix}[secret]`, secret: true });
    } else {
      out.push({ sign: " ", depth, text: `${prefix}${formatScalarLiteral(diff.value)}` });
    }
    return;
  }
  if (diff.op === "encoded") {
    if (keyLabel !== null) {
      out.push({ sign: " ", depth, text: `${keyLabel}:` });
      flattenContainerEntries(
        diff.diff.entries,
        diff.diff.op === "array",
        depth + 1,
        false,
        out,
      );
    } else {
      flattenContainerEntries(diff.diff.entries, diff.diff.op === "array", depth, false, out);
    }
    return;
  }
  if (diff.op === "object" || diff.op === "array") {
    if (keyLabel !== null) {
      out.push({ sign: " ", depth, text: `${keyLabel}:` });
      flattenContainerEntries(diff.entries, diff.op === "array", depth + 1, decodeString, out);
    } else {
      flattenContainerEntries(diff.entries, diff.op === "array", depth, decodeString, out);
    }
    return;
  }

  const { oldValue, newValue } = diff;
  if (oldValue === SECRET || newValue === SECRET) {
    const prefix = keyLabel !== null ? `${keyLabel}: ` : "";
    out.push({ sign: "-", depth, text: `${prefix}${formatScalarLiteral(oldValue)}`, secret: oldValue === SECRET ? true : undefined });
    out.push({ sign: "+", depth, text: `${prefix}${formatScalarLiteral(newValue)}`, secret: newValue === SECRET ? true : undefined });
    return;
  }

  if (isShortPlainScalar(oldValue) && isShortPlainScalar(newValue)) {
    const prefix = keyLabel !== null ? `${keyLabel}: ` : "";
    out.push({ sign: "-", depth, text: `${prefix}${formatScalarLiteral(oldValue)}` });
    out.push({ sign: "+", depth, text: `${prefix}${formatScalarLiteral(newValue)}` });
    return;
  }

  if (
    typeof oldValue === "string" &&
    typeof newValue === "string" &&
    !decodeJsonContainer(oldValue).ok &&
    !decodeJsonContainer(newValue).ok &&
    (oldValue.includes("\n") || newValue.includes("\n"))
  ) {
    if (keyLabel !== null) {
      out.push({ sign: " ", depth, text: `${keyLabel}:` });
      out.push(...lineDiff(oldValue, newValue, depth + 1));
    } else {
      out.push(...lineDiff(oldValue, newValue, depth));
    }
    return;
  }

  appendSignedValue(oldValue, keyLabel, "-", depth, out, decodeString);
  appendSignedValue(newValue, keyLabel, "+", depth, out, decodeString);
}

function flattenContainerEntries(
  entries: { key: string; diff: ValueDiff }[],
  isArray: boolean,
  depth: number,
  decodeString: boolean,
  out: DiffLine[],
): void {
  let sameRun = 0;
  const flushRun = () => {
    if (sameRun > 0) {
      const noun = isArray
        ? sameRun === 1
          ? "item"
          : "items"
        : sameRun === 1
          ? "key"
          : "keys";
      out.push({ sign: " ", depth, text: `… ${sameRun} unchanged ${noun}`, fold: true });
      sameRun = 0;
    }
  };
  for (const entry of entries) {
    if (entry.diff.op === "same") {
      sameRun += 1;
      continue;
    }
    flushRun();
    const label = isArray ? `[${entry.key}]` : entry.key;
    flattenValueDiff(entry.diff, depth, label, decodeString, out);
  }
  flushRun();
}

function isEntirelySecretValues(
  oldPresent: boolean,
  oldValue: unknown,
  newPresent: boolean,
  newValue: unknown,
): boolean {
  if (oldPresent && newPresent) {
    return isSecretConfig(oldValue) && isSecretConfig(newValue);
  }
  if (newPresent) return isSecretConfig(newValue);
  if (oldPresent) return isSecretConfig(oldValue);
  return false;
}

// Redaction can leave both sides of a changed value identical.
function hasRedaction(value: unknown): boolean {
  if (value === SECRET || value === "[secret]") return true;
  if (Array.isArray(value)) return value.some(hasRedaction);
  return isRecord(value) && Object.values(value).some(hasRedaction);
}

export function classifyPropertyChange(
  property: RunPropertyChange,
  options: { op: string; showInternal: boolean },
): PropertyView {
  const category = canonicalOperationCategory(options.op);
  const forcesReplacement = category === "replace" && property.kind.endsWith("-replace");

  if (!property.oldPresent && !property.newPresent) {
    const action =
      category === "create" || property.kind.startsWith("add")
        ? "added"
        : category === "delete" || property.kind.startsWith("delete")
          ? "removed"
          : "changed";
    return { kind: "unrecorded", action, forcesReplacement };
  }

  const rawOld = property.oldPresent ? sanitizePreservingSecrets(property.oldValue) : undefined;
  const rawNew = property.newPresent ? sanitizePreservingSecrets(property.newValue) : undefined;
  const oldVal = options.showInternal ? rawOld : stripInternalKeys(rawOld).value;
  const newVal = options.showInternal ? rawNew : stripInternalKeys(rawNew).value;

  const secretOnly =
    isEntirelySecretValues(
      property.oldPresent,
      property.oldValue,
      property.newPresent,
      property.newValue,
    ) ||
    (property.secret && property.oldPresent && property.newPresent && deepEqual(oldVal, newVal));

  if (secretOnly) {
    return {
      kind: "secret",
      action:
        property.oldPresent && property.newPresent
          ? "changed"
          : property.newPresent
            ? "added"
            : "removed",
      forcesReplacement,
    };
  }

  if (category === "create" || category === "delete") {
    const mode = category;
    const target = mode === "create" ? newVal : oldVal;
    const isJsonString = typeof target === "string" && decodeJsonContainer(target).ok;
    const isBlock =
      isJsonString ||
      Array.isArray(target) ||
      isRecord(target) ||
      (typeof target === "string" && (target.includes("\n") || target.length > SHORT_SCALAR_MAX));

    return {
      kind: "plain",
      mode,
      block: isBlock,
      text: isBlock ? prettyLines(target, true).join("\n") : formatScalarLiteral(target),
      hint: isJsonString ? "JSON document" : undefined,
      forcesReplacement: false,
    };
  }

  return classifyDiffPair(oldVal, newVal, property.oldPresent, property.newPresent, forcesReplacement);
}

export function classifyOutputChange(output: RunOutputChange): PropertyView {
  const oldVal = output.oldPresent ? sanitizePreservingSecrets(output.oldValue) : undefined;
  const newVal = output.newPresent ? sanitizePreservingSecrets(output.newValue) : undefined;

  const redactedUpdate =
    output.kind === "update" &&
    output.oldPresent &&
    output.newPresent &&
    hasRedaction(newVal) &&
    deepEqual(oldVal, newVal);

  if (
    redactedUpdate ||
    isEntirelySecretValues(output.oldPresent, output.oldValue, output.newPresent, output.newValue)
  ) {
    return {
      kind: "secret",
      action:
        output.oldPresent && output.newPresent
          ? "changed"
          : output.newPresent
            ? "added"
            : "removed",
      forcesReplacement: false,
    };
  }

  return classifyDiffPair(oldVal, newVal, output.oldPresent, output.newPresent, false);
}

function classifyDiffPair(
  oldVal: unknown,
  newVal: unknown,
  oldPresent: boolean,
  newPresent: boolean,
  forcesReplacement: boolean,
): PropertyView {
  if (!oldPresent && !newPresent) {
    return { kind: "unrecorded", action: "changed", forcesReplacement };
  }

  const effectiveOld = oldPresent ? oldVal : undefined;
  const effectiveNew = newPresent ? newVal : undefined;

  if (isShortPlainScalar(effectiveOld) && isShortPlainScalar(effectiveNew)) {
    if (!oldPresent && newPresent) {
      return {
        kind: "inline",
        action: "add",
        newText: formatScalarLiteral(effectiveNew),
        forcesReplacement,
      };
    }
    if (oldPresent && !newPresent) {
      return {
        kind: "inline",
        action: "remove",
        oldText: formatScalarLiteral(effectiveOld),
        forcesReplacement,
      };
    }
    return {
      kind: "inline",
      action: "update",
      oldText: formatScalarLiteral(effectiveOld),
      newText: formatScalarLiteral(effectiveNew),
      forcesReplacement,
    };
  }

  if (typeof effectiveOld === "string" && typeof effectiveNew === "string") {
    const oldDecoded = decodeJsonContainer(effectiveOld);
    const newDecoded = decodeJsonContainer(effectiveNew);
    if (oldDecoded.ok && newDecoded.ok) {
      if (deepEqual(oldDecoded.value, newDecoded.value)) {
        return {
          kind: "formatting",
          hint: "JSON document",
          forcesReplacement,
        };
      }
      const structural = diffValue(oldDecoded.value, newDecoded.value, { decodeStrings: false });
      return {
        kind: "lines",
        hint: "JSON document",
        lines: buildDiffLines(structural, 0, null, false),
        forcesReplacement,
      };
    }
  }

  if (
    (!oldPresent && typeof effectiveNew === "string" && decodeJsonContainer(effectiveNew).ok) ||
    (!newPresent && typeof effectiveOld === "string" && decodeJsonContainer(effectiveOld).ok)
  ) {
    const sign = newPresent ? "+" : "-";
    const lines = prettyLines(newPresent ? effectiveNew : effectiveOld, true).map((text) => ({
      sign,
      depth: 0,
      text,
    })) satisfies DiffLine[];
    return {
      kind: "lines",
      hint: "JSON document",
      lines,
      forcesReplacement,
    };
  }

  if (oldPresent && newPresent && isTypeMismatch(effectiveOld, effectiveNew)) {
    const oldLines = prettyLines(effectiveOld, true).map((text) => ({
      sign: "-" as const,
      depth: 0,
      text,
      secret: text === "[secret]" ? (true as const) : undefined,
    }));
    const newLines = prettyLines(effectiveNew, true).map((text) => ({
      sign: "+" as const,
      depth: 0,
      text,
      secret: text === "[secret]" ? (true as const) : undefined,
    }));
    const oldKind = valueKindLabel(effectiveOld);
    const newKind = valueKindLabel(effectiveNew);
    return {
      kind: "lines",
      hint: `${oldKind} → ${newKind}`,
      lines: [...oldLines, ...newLines],
      forcesReplacement,
    };
  }

  if (
    typeof effectiveOld === "string" &&
    typeof effectiveNew === "string" &&
    !decodeJsonContainer(effectiveOld).ok &&
    !decodeJsonContainer(effectiveNew).ok
  ) {
    return {
      kind: "lines",
      lines: lineDiff(effectiveOld, effectiveNew, 0),
      forcesReplacement,
    };
  }

  if (
    (!oldPresent && typeof effectiveNew === "string") ||
    (!newPresent && typeof effectiveOld === "string")
  ) {
    const sign = newPresent ? ("+" as const) : ("-" as const);
    const text = (newPresent ? effectiveNew : effectiveOld) as string;
    const split = text.includes("\n") ? text.split("\n") : [JSON.stringify(text)];
    return {
      kind: "lines",
      lines: split.map((line) => ({ sign, depth: 0, text: line })),
      forcesReplacement,
    };
  }

  const structural = diffValue(effectiveOld, effectiveNew, { decodeStrings: true });
  return {
    kind: "lines",
    lines: buildDiffLines(structural, 0, null, true),
    forcesReplacement,
  };
}
