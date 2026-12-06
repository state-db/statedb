import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ChevronRight } from "lucide-react";
import { useMemo } from "react";

import {
  classifyPropertyChange,
  isPropertyVisible,
} from "@/components/run/change-diff";
import { PropertyDiffTable, type PropertyTableItem } from "@/components/run/PropertyDiffTable";
import type { ResourceEventStatus } from "@/components/run/run-events";
import { canonicalOperationCategory, operationTone } from "@/components/run/run-model";
import { SdkToneBadge, type ToneVariant } from "@/components/sdk/controls";
import { focusRing } from "@/components/sdk/styles";
import type { RunResourceChange } from "@/lib/api";
import { cn } from "@/lib/utils";

export function ResourceChangeCard({
  change,
  eventStatus,
  open,
  onOpenChange,
  showInternal,
  onShowInternal,
  refresh,
  preview,
}: {
  change: RunResourceChange;
  eventStatus?: ResourceEventStatus;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  showInternal: boolean;
  onShowInternal: () => void;
  refresh: boolean;
  preview: boolean;
}) {
  const category = canonicalOperationCategory(change.op);
  const failed = Boolean(eventStatus?.failed);
  const inFlight = Boolean(eventStatus?.inFlight) && !failed;
  const diagnostics = eventStatus?.diagnostics ?? [];

  const visibleProperties = useMemo(
    () => change.properties.filter((property) => isPropertyVisible(property, showInternal)),
    [change.properties, showInternal],
  );
  const allHiddenInternal = !showInternal && visibleProperties.length === 0 && change.properties.length > 0;

  const classifiedItems = useMemo<PropertyTableItem[]>(() => {
    if (!open || visibleProperties.length === 0) return [];
    const items = visibleProperties.map((property) => ({
      key: `${change.sequence}-${property.path}`,
      label: property.path,
      view: classifyPropertyChange(property, { op: change.op, showInternal }),
    }));
    return items.sort((a, b) => {
      if (a.view.forcesReplacement !== b.view.forcesReplacement) {
        return a.view.forcesReplacement ? -1 : 1;
      }
      return a.label.localeCompare(b.label);
    });
  }, [change.op, change.sequence, open, showInternal, visibleProperties]);

  const badge = resolveCardBadge({ op: change.op, category, failed, inFlight, preview });

  return (
    <Collapsible
      open={open}
      onOpenChange={onOpenChange}
      className={cn(
        "overflow-hidden rounded-xl border bg-card",
        failed && "border-destructive/40",
      )}
    >
      <CollapsibleTrigger
        aria-label={`Toggle ${change.name} (${change.type}) changes`}
        className={cn(
          "flex w-full cursor-pointer items-center gap-3 bg-card px-4 py-2.5 text-left transition-colors hover:bg-accent/40 data-open:[&_[data-chevron]]:rotate-90",
          focusRing,
        )}
      >
        <ChevronRight
          data-chevron=""
          className="size-3.5 shrink-0 text-muted-foreground transition-transform duration-150"
          aria-hidden="true"
        />

        <div className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold text-foreground">
            {change.name}
          </span>
          <span
            className="block truncate font-mono text-xs text-muted-foreground"
            title={change.urn}
          >
            {change.type}
          </span>
        </div>

        <div className="flex shrink-0 items-center gap-2.5">
          {!open && visibleProperties.length > 0 && (
            <span className="text-xs text-muted-foreground tabular-nums">
              {visibleProperties.length}{" "}
              {visibleProperties.length === 1 ? "property" : "properties"}
            </span>
          )}
          <SdkToneBadge tone={badge.tone}>
            {badge.dot && (
              <span
                aria-hidden="true"
                className={cn(
                  "size-1.5 rounded-full bg-current",
                  badge.pulse && "animate-pulse",
                )}
              />
            )}
            {badge.text}
          </SdkToneBadge>
        </div>
      </CollapsibleTrigger>

      <CollapsiblePanel>
        <div className="border-t px-4 py-1">
          {diagnostics.length > 0 && (
            <div className="my-2.5 flex flex-col gap-2">
              {diagnostics.map((diag) => (
                <div
                  key={diag.sequence}
                  className={cn(
                    "rounded-lg border px-3 py-2.5",
                    diag.severity === "error"
                      ? "border-destructive/30 bg-destructive/8"
                      : diag.severity === "warning"
                        ? "border-warning/35 bg-warning/8"
                        : "bg-muted/40",
                  )}
                >
                  <p
                    className={cn(
                      "text-xs font-semibold",
                      diag.severity === "error"
                        ? "text-destructive"
                        : diag.severity === "warning"
                          ? "text-warning"
                          : "text-foreground",
                    )}
                  >
                    {diag.severity === "error"
                      ? "Error"
                      : diag.severity === "warning"
                        ? "Warning"
                        : "Info"}
                  </p>
                  <pre className="mt-1 font-mono text-xs leading-relaxed whitespace-pre-wrap wrap-anywhere text-foreground">
                    {diag.message}
                  </pre>
                </div>
              ))}
            </div>
          )}

          {classifiedItems.length > 0 ? (
            <PropertyDiffTable items={classifiedItems} />
          ) : allHiddenInternal ? (
            <p className="py-2.5 text-xs text-muted-foreground">
              Only internal properties changed.{" "}
              <Button
                onClick={onShowInternal}
                className={cn(
                  "cursor-pointer font-medium text-primary underline underline-offset-2 hover:text-primary/80",
                  focusRing,
                )}
              >
                Show internal properties
              </Button>
            </p>
          ) : (
            <p className="py-2.5 text-xs text-muted-foreground">
              {refresh
                ? category === "delete"
                  ? "Not found during refresh; removed from state."
                  : "State updated during refresh; no property details recorded."
                : "No property changes recorded."}
            </p>
          )}
        </div>
      </CollapsiblePanel>
    </Collapsible>
  );
}

function resolveCardBadge({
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
}): { tone: ToneVariant; text: string; dot?: boolean; pulse?: boolean } {
  const shortOp =
    category === "replace"
      ? "replace"
      : category === "create"
        ? "create"
        : category === "delete"
          ? "delete"
          : category === "update" || category === "refresh"
            ? "update"
            : op;

  if (failed) {
    return { tone: "destructive", text: `${shortOp} failed`, dot: true };
  }
  if (inFlight) {
    if (preview) return { tone: "info", text: "checking", dot: true, pulse: true };
    const gerund =
      shortOp === "create"
        ? "creating"
        : shortOp === "delete"
          ? "deleting"
          : shortOp === "replace"
            ? "replacing"
            : "updating";
    return { tone: "info", text: gerund, dot: true, pulse: true };
  }
  return { tone: operationTone(op), text: shortOp };
}
