import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ChevronRight } from "lucide-react";

import { classifyPropertyChange, isPropertyVisible } from "@/components/run/change-diff";
import {
  PropertyDiffTable,
  propertyViewLines,
  type PropertyTableItem,
} from "@/components/run/PropertyDiffTable";
import type { ResourceEventStatus } from "@/components/run/run-events";
import { OP_TONE_CLASS, opName, opPrefix, opTone, shortDiff } from "@/components/run/run-log-format";
import { canonicalOperationCategory, movedFromName } from "@/components/run/run-model";
import { focusRing } from "@/components/sdk/styles";
import type { RunResourceChange } from "@/lib/api";
import { cn } from "@/lib/utils";

export interface ClassifiedChange {
  items: PropertyTableItem[];
  hiddenInternalOnly: boolean;
  lineCount: number;
}

export function classifyChange(change: RunResourceChange, showInternal: boolean): ClassifiedChange {
  const visible = change.properties.filter((property) => isPropertyVisible(property, showInternal));
  const items = visible
    .map((property) => ({
      key: `${change.sequence}-${property.path}`,
      label: property.path,
      view: classifyPropertyChange(property, { op: change.op, showInternal }),
    }))
    .sort((a, b) => {
      if (a.view.forcesReplacement !== b.view.forcesReplacement) {
        return a.view.forcesReplacement ? -1 : 1;
      }
      return a.label.localeCompare(b.label);
    });
  return {
    items,
    hiddenInternalOnly: !showInternal && visible.length === 0 && change.properties.length > 0,
    lineCount: items.reduce((sum, item) => sum + propertyViewLines(item.view), 0),
  };
}

const severityClass = {
  error: "text-coral-lit",
  warning: "text-gold-lit",
  info: "text-mist",
} as const;

export function ResourceChangeCard({
  change,
  resourceLabel,
  classified,
  eventStatus,
  open,
  onOpenChange,
  onShowInternal,
  refresh,
  preview,
}: {
  change: RunResourceChange;
  resourceLabel: string;
  classified: ClassifiedChange;
  eventStatus?: ResourceEventStatus;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onShowInternal: () => void;
  refresh: boolean;
  preview: boolean;
}) {
  const category = canonicalOperationCategory(change.op);
  const failed = Boolean(eventStatus?.failed);
  const inFlight = Boolean(eventStatus?.inFlight) && !failed;
  const diagnostics = eventStatus?.diagnostics ?? [];
  const { items, hiddenInternalOnly } = classified;

  const status = statusText({ op: change.op, category, failed, inFlight, preview });
  const tone = OP_TONE_CLASS[opTone(change.op)];
  const diff = shortDiff(change.op, change.properties);
  const movedFrom = movedFromName(change);
  const changeInfo = diff
    ? `[${diff}]`
    : items.length > 0
      ? `${items.length} ${items.length === 1 ? "property" : "properties"}`
      : "";
  const info = [movedFrom ? `moved from ${movedFrom}` : "", changeInfo].filter(Boolean).join(" · ");

  return (
    <Collapsible
      open={open}
      onOpenChange={onOpenChange}
      className="col-span-6 grid grid-cols-subgrid"
    >
      <CollapsibleTrigger
        aria-label={`Toggle ${resourceLabel} changes`}
        className={cn(
          "col-span-6 grid cursor-pointer grid-cols-subgrid rounded-sm text-left hover:bg-shelf/50 data-open:[&_[data-chevron]]:rotate-90",
          focusRing,
        )}
      >
        <ChevronRight
          data-chevron=""
          aria-hidden="true"
          className="mt-[3px] size-3.5 text-haze-lit transition-transform duration-150"
        />
        <span className={cn("font-semibold", tone)}>{opPrefix(change.op)}</span>
        <span>{change.type}</span>
        <span>{change.name}</span>
        <span
          className={cn(
            failed ? "text-coral-lit" : inFlight && change.op !== "move" ? "animate-pulse text-(--tide-lit)" : tone,
          )}
        >
          {failed ? `**${status}**` : status}
        </span>
        <span className="text-haze-lit">{info}</span>
      </CollapsibleTrigger>

      <CollapsiblePanel className="col-span-5 col-start-2">
        <div className="pb-3">
          <div className="text-haze-lit">{`    [urn=${change.urn}]`}</div>
          {movedFrom && <div className="text-haze-lit">{`    moved from ${movedFrom}`}</div>}

          {diagnostics.map((diag) => {
            const prefix = `${diag.severity}: `;
            const text = diag.message.replace(/\s+$/, "");
            const lines = (text.startsWith(prefix) ? text.slice(prefix.length) : text).split("\n");
            return (
              <div key={diag.sequence} className={severityClass[diag.severity]}>
                {lines.map((line, index) => (
                  <div key={`${index}:${line}`}>
                    {index === 0 ? `    ${prefix}` : " ".repeat(4 + prefix.length)}
                    <span>{line}</span>
                  </div>
                ))}
              </div>
            );
          })}

          {items.length > 0 ? (
            <PropertyDiffTable items={items} resourceLabel={resourceLabel} />
          ) : hiddenInternalOnly ? (
            <div className="text-haze-lit">
              {"    Only internal properties changed. "}
              <Button
                aria-label={`Show all internal properties (${resourceLabel})`}
                onClick={onShowInternal}
                className={cn(
                  "cursor-pointer rounded-sm text-(--tide-lit) underline underline-offset-3",
                  focusRing,
                )}
              >
                Show all internal properties
              </Button>
            </div>
          ) : change.op === "move" ? null : (
            <div className="text-haze-lit">
              {"    "}
              {refresh
                ? category === "delete"
                  ? preview
                    ? "Not found during refresh."
                    : "Not found during refresh; removed from state."
                  : preview
                    ? "Differs from state; no property details recorded."
                    : "State updated during refresh; no property details recorded."
                : "No property changes recorded."}
            </div>
          )}
        </div>
      </CollapsiblePanel>
    </Collapsible>
  );
}

function statusText({
  op,
  category,
  failed,
  inFlight,
  preview,
}: {
  op: string;
  category: ReturnType<typeof canonicalOperationCategory>;
  failed: boolean;
  inFlight: boolean;
  preview: boolean;
}): string {
  const shortOp =
    category === "replace"
      ? "replace"
      : category === "create"
        ? "create"
        : category === "delete"
          ? "delete"
          : category === "update" || category === "refresh"
            ? "update"
            : opName(op);

  if (failed) return `${shortOp} failed`;
  // A planned move is known when the plan is read; it has no check to wait for.
  if (op === "move") return inFlight && !preview ? "moving" : "move";
  if (inFlight) {
    if (preview) return "checking";
    return shortOp === "create"
      ? "creating"
      : shortOp === "delete"
        ? "deleting"
        : shortOp === "replace"
          ? "replacing"
          : shortOp === "forget"
            ? "forgetting"
            : "updating";
  }
  return shortOp;
}
