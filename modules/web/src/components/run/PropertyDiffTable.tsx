import { Button } from "@ui-sdk/react/button";
import { useState } from "react";

import { SecretBadge } from "@/components/console/SecretBadge";
import type { DiffLine, PropertyView } from "@/components/run/change-diff";
import { sdkButtonClass } from "@/components/sdk/styles";
import { cn } from "@/lib/utils";

const LARGE_BLOCK_THRESHOLD = 40;
const COLLAPSED_BLOCK_LINES = 24;
const LARGE_SCALAR_CHARS = 2_000;
const LARGE_PROPERTY_LIST_THRESHOLD = 30;
const COLLAPSED_PROPERTY_ROWS = 20;

export interface PropertyTableItem {
  key: string;
  label: string;
  view: PropertyView;
}

export function PropertyDiffTable({ items }: { items: PropertyTableItem[] }) {
  const [showAllRows, setShowAllRows] = useState(false);
  const clamped = !showAllRows && items.length > LARGE_PROPERTY_LIST_THRESHOLD;
  const visible = clamped ? items.slice(0, COLLAPSED_PROPERTY_ROWS) : items;
  const hiddenCount = items.length - visible.length;

  return (
    <div className="divide-y divide-border/70">
      {visible.map((item) => (
        <PropertyDiffRow key={item.key} label={item.label} view={item.view} />
      ))}
      {hiddenCount > 0 && (
        <div className="py-2">
          <Button
            onClick={() => setShowAllRows(true)}
            className={sdkButtonClass("ghost", "xs")}
          >
            Show {hiddenCount} more {hiddenCount === 1 ? "property" : "properties"}
          </Button>
        </div>
      )}
    </div>
  );
}

export function PropertyDiffRow({
  label,
  view,
}: {
  label: string;
  view: PropertyView;
}) {
  const hint =
    view.kind === "lines" || view.kind === "formatting" || view.kind === "plain"
      ? view.hint
      : undefined;

  return (
    <div className="grid gap-x-4 gap-y-1 py-2.5 sm:grid-cols-[minmax(0,13rem)_minmax(0,1fr)]">
      <div className="min-w-0">
        <span className="block font-mono text-xs font-medium text-foreground wrap-anywhere">
          {label}
        </span>
        {view.forcesReplacement && (
          <span className="mt-0.5 block text-[11px] text-replace">forces replacement</span>
        )}
        {hint && (
          <span className="mt-0.5 block text-[11px] text-muted-foreground">{hint}</span>
        )}
      </div>

      <div className="min-w-0 font-mono text-xs leading-5">
        {view.kind === "secret" && (
          <span className="inline-flex flex-wrap items-center gap-2">
            <SecretBadge />
            <span className="font-sans text-xs text-muted-foreground">
              {view.action === "changed"
                ? "value changed"
                : view.action === "added"
                  ? "added"
                  : "removed"}
            </span>
          </span>
        )}

        {view.kind === "inline" && (
          <InlineDiff
            action={view.action}
            oldText={view.oldText}
            newText={view.newText}
          />
        )}

        {view.kind === "formatting" && (
          <span className="font-sans text-xs text-muted-foreground">
            JSON formatting changed; content is identical.
          </span>
        )}

        {view.kind === "plain" && (
          <PlainValue mode={view.mode} block={view.block} text={view.text} />
        )}

        {view.kind === "lines" && <DiffBlock lines={view.lines} />}
      </div>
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
      <span className="inline-flex flex-wrap items-baseline gap-2">
        <span className="wrap-anywhere text-foreground">{newText}</span>
        <span className="font-sans text-[11px] text-muted-foreground">added</span>
      </span>
    );
  }
  if (action === "remove") {
    return (
      <span className="inline-flex flex-wrap items-baseline gap-2">
        <span className="wrap-anywhere text-muted-foreground">{oldText}</span>
        <span className="font-sans text-[11px] text-muted-foreground">removed</span>
      </span>
    );
  }
  return (
    <span className="inline-flex flex-wrap items-baseline gap-x-1.5 gap-y-0.5">
      <span className="wrap-anywhere text-muted-foreground">{oldText}</span>
      <span aria-hidden="true" className="text-muted-foreground/60 select-none">
        →
      </span>
      <span className="wrap-anywhere text-foreground">{newText}</span>
    </span>
  );
}

export function PlainValue({
  mode,
  block,
  text,
}: {
  mode: "create" | "delete";
  block: boolean;
  text: string;
}) {
  const [expanded, setExpanded] = useState(false);
  const lineList = block ? text.split("\n") : null;
  const tooManyLines = lineList !== null && lineList.length > LARGE_BLOCK_THRESHOLD;
  const tooManyChars = !tooManyLines && text.length > LARGE_SCALAR_CHARS;

  if (!block) {
    return (
      <span
        className={cn(
          "wrap-anywhere",
          mode === "delete" ? "text-muted-foreground" : "text-foreground",
        )}
      >
        {text}
      </span>
    );
  }

  const displayedText =
    tooManyLines && !expanded
      ? lineList.slice(0, COLLAPSED_BLOCK_LINES).join("\n")
      : text;

  return (
    <div className="overflow-hidden rounded-lg border bg-muted/25">
      <pre
        className={cn(
          "scroll-thin overflow-x-auto px-3 py-2 font-mono text-xs leading-5 whitespace-pre-wrap wrap-anywhere",
          mode === "delete" ? "text-muted-foreground" : "text-foreground",
          tooManyChars && !expanded && "line-clamp-6",
          expanded && "max-h-[36rem] overflow-y-auto",
        )}
      >
        {displayedText}
      </pre>
      {(tooManyLines || tooManyChars) && (
        <div className="border-t">
          <Button
            onClick={() => setExpanded((current) => !current)}
            className={sdkButtonClass("ghost", "xs", "w-full rounded-none")}
          >
            {expanded
              ? tooManyLines
                ? "Show fewer lines"
                : "Show less"
              : tooManyLines
                ? `Show all ${lineList.length.toLocaleString()} lines`
                : "Show full value"}
          </Button>
        </div>
      )}
    </div>
  );
}

export function DiffBlock({ lines }: { lines: DiffLine[] }) {
  const [expanded, setExpanded] = useState(false);
  const needsClamp = lines.length > LARGE_BLOCK_THRESHOLD;
  const visibleLines = needsClamp && !expanded ? lines.slice(0, COLLAPSED_BLOCK_LINES) : lines;

  return (
    <div className="overflow-hidden rounded-lg border bg-muted/25">
      <div
        className={cn(
          "scroll-thin overflow-x-auto py-1 font-mono text-xs leading-5",
          expanded && "max-h-[36rem] overflow-y-auto",
        )}
      >
        {visibleLines.map((line, index) => (
          <div
            key={`${index}-${line.sign}-${line.depth}-${line.text}`}
            className={cn(
              "grid grid-cols-[1.5rem_minmax(0,1fr)]",
              line.sign === "-" && "bg-destructive/8",
              line.sign === "+" && "bg-success/8",
            )}
          >
            <span className="text-center select-none">
              {line.sign === "-" && (
                <>
                  <span aria-hidden="true" className="text-destructive">
                    −
                  </span>
                  <span className="sr-only">removed</span>
                </>
              )}
              {line.sign === "+" && (
                <>
                  <span aria-hidden="true" className="text-success">
                    +
                  </span>
                  <span className="sr-only">added</span>
                </>
              )}
            </span>
            <span
              style={{ paddingLeft: `${line.depth}rem` }}
              className={cn(
                "pr-3 whitespace-pre-wrap wrap-anywhere",
                line.fold || line.secret || line.sign === " "
                  ? "text-muted-foreground"
                  : "text-foreground",
              )}
            >
              {line.text}
            </span>
          </div>
        ))}
      </div>

      {needsClamp && (
        <div className="border-t">
          <Button
            onClick={() => setExpanded((current) => !current)}
            className={sdkButtonClass("ghost", "xs", "w-full rounded-none")}
          >
            {expanded
              ? "Show fewer lines"
              : `Show all ${lines.length.toLocaleString()} lines`}
          </Button>
        </div>
      )}
    </div>
  );
}
