import { Button } from "@ui-sdk/react/button";
import { useState, type ReactNode } from "react";

import type { DiffLine, PropertyView } from "@/components/run/change-diff";
import { focusRing } from "@/components/sdk/styles";
import { cn } from "@/lib/utils";

const LARGE_BLOCK_THRESHOLD = 40;
const COLLAPSED_BLOCK_LINES = 24;
const LARGE_SCALAR_CHARS = 2_000;
const LARGE_PROPERTY_LIST_THRESHOLD = 30;
const COLLAPSED_PROPERTY_ROWS = 20;
const MAX_ALIGNED_LABEL = 32;

export interface PropertyTableItem {
  key: string;
  label: string;
  view: PropertyView;
}

const linkButton = cn(
  "cursor-pointer rounded-sm text-(--tide-lit) underline decoration-(--tide-lit)/40 underline-offset-3 hover:decoration-(--tide-lit)",
  focusRing,
);

// Rendered line count of a property, used to decide which resources start open.
export function propertyViewLines(view: PropertyView): number {
  if (view.kind === "lines") return 1 + Math.min(view.lines.length, LARGE_BLOCK_THRESHOLD + 1);
  if (view.kind === "plain" && view.block) {
    let lines = 1;
    for (const char of view.text) {
      if (char === "\n" && ++lines > LARGE_BLOCK_THRESHOLD) break;
    }
    return 1 + lines;
  }
  return 1;
}

export function alignedLabelWidth(labels: string[]): number {
  let width = 0;
  for (const label of labels) {
    if (label.length <= MAX_ALIGNED_LABEL) width = Math.max(width, label.length);
  }
  return width;
}

export function PropertyDiffTable({
  items,
  resourceLabel,
}: {
  items: PropertyTableItem[];
  resourceLabel: string;
}) {
  const [showAllRows, setShowAllRows] = useState(false);
  const clamped = !showAllRows && items.length > LARGE_PROPERTY_LIST_THRESHOLD;
  const visible = clamped ? items.slice(0, COLLAPSED_PROPERTY_ROWS) : items;
  const hiddenCount = items.length - visible.length;
  const labelWidth = alignedLabelWidth(visible.map((item) => item.label));

  return (
    <div>
      {visible.map((item) => (
        <PropertyDiffRow
          key={item.key}
          label={item.label}
          view={item.view}
          labelWidth={labelWidth}
          resourceLabel={resourceLabel}
        />
      ))}
      {hiddenCount > 0 && (
        <div>
          {"    … "}
          <Button
            aria-label={`Show ${hiddenCount} more ${hiddenCount === 1 ? "property" : "properties"} on ${resourceLabel}`}
            onClick={() => setShowAllRows(true)}
            className={linkButton}
          >
            Show {hiddenCount} more {hiddenCount === 1 ? "property" : "properties"}
          </Button>
        </div>
      )}
    </div>
  );
}

function headerSign(view: PropertyView): { sign: string; tone: string; tint?: string } {
  if (view.kind === "secret" || view.kind === "unrecorded") {
    if (view.action === "added") return { sign: "+ ", tone: "text-kelp-lit" };
    if (view.action === "removed") return { sign: "- ", tone: "text-coral-lit" };
    return { sign: "~ ", tone: "text-gold-lit" };
  }
  if (view.kind === "inline") {
    if (view.action === "add") return { sign: "+ ", tone: "text-kelp-lit", tint: "bg-kelp-lit/10" };
    if (view.action === "remove") {
      return { sign: "- ", tone: "text-coral-lit", tint: "bg-coral-lit/10" };
    }
    return { sign: "~ ", tone: "text-gold-lit" };
  }
  if (view.kind === "plain") {
    return view.mode === "create"
      ? { sign: "+ ", tone: "text-kelp-lit" }
      : { sign: "- ", tone: "text-coral-lit" };
  }
  if (view.kind === "formatting") return { sign: "~ ", tone: "text-haze-lit" };
  return { sign: "~ ", tone: "text-gold-lit" };
}

export function PropertyDiffRow({
  label,
  view,
  labelWidth = 0,
  resourceLabel,
}: {
  label: string;
  view: PropertyView;
  labelWidth?: number;
  resourceLabel: string;
}) {
  const scope = `${label} on ${resourceLabel}`;
  const { sign, tone, tint } = headerSign(view);
  const hint =
    view.kind === "lines" || view.kind === "formatting" || view.kind === "plain"
      ? view.hint
      : undefined;

  let inline: ReactNode = null;
  if (view.kind === "secret") {
    inline = (
      <>
        [secret]{" "}
        <span className="text-haze">
          {view.action === "changed"
            ? "value changed"
            : view.action === "added"
              ? "added"
              : "removed"}
        </span>
      </>
    );
  } else if (view.kind === "unrecorded") {
    inline = <span className="text-haze">Value not recorded</span>;
  } else if (view.kind === "inline") {
    inline = <InlineDiff action={view.action} oldText={view.oldText} newText={view.newText} />;
  } else if (view.kind === "formatting") {
    inline = <span className="text-haze">JSON formatting changed; content is identical.</span>;
  } else if (view.kind === "plain" && !view.block) {
    inline = (
      <span className={view.mode === "delete" ? "text-haze-lit" : undefined}>{view.text}</span>
    );
  }

  return (
    <div>
      <div className={tint}>
        <span className={cn("font-semibold", view.forcesReplacement ? "text-biolume" : tone)}>
          {sign}
        </span>
        <span className="font-semibold">{label}</span>
        {inline !== null && (
          <>
            {" ".repeat(Math.max(2, labelWidth - label.length + 2))}
            {inline}
          </>
        )}
        {view.forcesReplacement && (
          <>
            {"  "}
            <span className="text-biolume">forces replacement</span>
          </>
        )}
        {hint && (
          <>
            <span className="text-haze">{"  · "}</span>
            <span className="text-haze">{hint}</span>
          </>
        )}
      </div>
      {view.kind === "lines" && <DiffBlock lines={view.lines} scope={scope} />}
      {view.kind === "plain" && view.block && <PlainValue mode={view.mode} text={view.text} scope={scope} />}
    </div>
  );
}

export function InlineDiff({
  action,
  oldText,
  newText,
}: {
  action: "add" | "remove" | "update";
  oldText?: string;
  newText?: string;
}) {
  if (action === "add") {
    return (
      <>
        <span className="text-kelp-lit">{newText}</span>
        <span className="sr-only"> added</span>
      </>
    );
  }
  if (action === "remove") {
    return (
      <>
        <span className="text-coral-lit">{oldText}</span>
        <span className="sr-only"> removed</span>
      </>
    );
  }
  return (
    <>
      <span className="text-haze-lit">{oldText}</span>
      <span className="text-haze">{" => "}</span>
      <span>{newText}</span>
    </>
  );
}

export function PlainValue({
  mode,
  text,
  scope,
}: {
  mode: "create" | "delete";
  text: string;
  scope: string;
}) {
  const [expanded, setExpanded] = useState(false);
  const lineList = text.split("\n");
  const tooManyLines = lineList.length > LARGE_BLOCK_THRESHOLD;
  const tooManyChars = !tooManyLines && text.length > LARGE_SCALAR_CHARS;

  const shown =
    expanded || (!tooManyLines && !tooManyChars)
      ? lineList
      : tooManyLines
        ? lineList.slice(0, COLLAPSED_BLOCK_LINES)
        : `${text.slice(0, LARGE_SCALAR_CHARS)}…`.split("\n");

  const toggleText = expanded
    ? tooManyLines
      ? "Show fewer lines"
      : "Show less"
    : tooManyLines
      ? `Show all ${lineList.length.toLocaleString()} lines`
      : "Show full value";

  return (
    <div className={mode === "delete" ? "text-haze-lit" : undefined}>
      {shown.map((line, index) => (
        <div key={`${index}:${line}`} className="pl-[4ch]">
          {line}
        </div>
      ))}
      {(tooManyLines || tooManyChars) && (
        <div className="pl-[4ch] text-haze">
          {"… "}
          <Button
            aria-label={`${toggleText} of ${scope}`}
            onClick={() => setExpanded((current) => !current)}
            className={linkButton}
          >
            {toggleText}
          </Button>
        </div>
      )}
    </div>
  );
}

const lineTone: Record<DiffLine["sign"], string> = {
  "+": "bg-kelp-lit/10 text-kelp-lit",
  "-": "bg-coral-lit/10 text-coral-lit",
  " ": "",
};

export function DiffBlock({ lines, scope }: { lines: DiffLine[]; scope: string }) {
  const [expanded, setExpanded] = useState(false);
  const needsClamp = lines.length > LARGE_BLOCK_THRESHOLD;
  const visibleLines = needsClamp && !expanded ? lines.slice(0, COLLAPSED_BLOCK_LINES) : lines;
  const toggleText = expanded ? "Show fewer lines" : `Show all ${lines.length.toLocaleString()} lines`;

  return (
    <div>
      {visibleLines.map((line, index) => (
        <div
          key={`${index}-${line.sign}-${line.depth}-${line.text}`}
          className={cn("grid grid-cols-[2ch_auto]", lineTone[line.sign])}
        >
          <span className="font-semibold select-none">
            {line.sign === "-" && (
              <>
                <span aria-hidden="true">-</span>
                <span className="sr-only">removed</span>
              </>
            )}
            {line.sign === "+" && (
              <>
                <span aria-hidden="true">+</span>
                <span className="sr-only">added</span>
              </>
            )}
          </span>
          <span
            style={{ paddingLeft: `${2 + line.depth * 2}ch` }}
            className={cn(
              line.fold ? "text-haze" : line.secret && "text-haze-lit",
            )}
          >
            {line.text}
          </span>
        </div>
      ))}

      {needsClamp && (
        <div className="pl-[4ch] text-haze">
          {"… "}
          <Button
            aria-label={`${toggleText} of ${scope}`}
            onClick={() => setExpanded((current) => !current)}
            className={linkButton}
          >
            {toggleText}
          </Button>
        </div>
      )}
    </div>
  );
}
