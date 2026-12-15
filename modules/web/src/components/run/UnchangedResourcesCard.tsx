import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ChevronRight } from "lucide-react";

import { focusRing } from "@/components/sdk/styles";
import type { RunResourceChange } from "@/lib/api";
import { cn } from "@/lib/utils";

export const UNCHANGED_PAGE_SIZE = 50;
const NAME_COLLATOR = new Intl.Collator();

export interface UnchangedResourceItem {
  kind: "unchanged" | "refreshed";
  change: RunResourceChange;
}

export function buildUnchangedItems(
  unchanged: RunResourceChange[],
  activity: RunResourceChange[],
): UnchangedResourceItem[] {
  const items: UnchangedResourceItem[] = [
    ...unchanged.map((change) => ({ kind: "unchanged" as const, change })),
    ...activity.map((change) => ({ kind: "refreshed" as const, change })),
  ];
  return items.sort(
    (a, b) =>
      NAME_COLLATOR.compare(a.change.name, b.change.name) ||
      a.change.sequence - b.change.sequence,
  );
}

export function UnchangedResourcesCard({
  items,
  totalCount,
  filteredCount,
  unchangedCount,
  activityCount,
  filtered,
  open,
  onOpenChange,
  spaced,
}: {
  items: UnchangedResourceItem[];
  totalCount: number;
  filteredCount: number;
  unchangedCount: number;
  activityCount: number;
  filtered: boolean;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  spaced: boolean;
}) {
  if (totalCount === 0) return null;

  return (
    <Collapsible
      open={open}
      onOpenChange={onOpenChange}
      className={cn("col-span-6 grid grid-cols-subgrid", spaced && "mt-3")}
    >
      <CollapsibleTrigger
        aria-label={open ? "Hide unchanged resources" : "Show unchanged resources"}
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
        <span />
        <span className="col-span-4 text-haze-lit">
          {filtered ? (
            <>
              {filteredCount.toLocaleString()} of {totalCount.toLocaleString()}{" "}
              {unchangedCount > 0 ? "unchanged" : "refreshed without changes"}
            </>
          ) : unchangedCount > 0 ? (
            <>
              {unchangedCount.toLocaleString()} unchanged
              {activityCount > 0 && (
                <span className="text-haze">
                  {" "}
                  · {activityCount.toLocaleString()} refreshed without changes
                </span>
              )}
            </>
          ) : (
            <>{activityCount.toLocaleString()} refreshed without changes</>
          )}
        </span>
      </CollapsibleTrigger>

      <CollapsiblePanel className="col-span-6 grid grid-cols-subgrid">
        {filteredCount === 0 ? (
          <div className="col-span-5 col-start-2 text-haze-lit">
            {"    No unchanged resources match."}
          </div>
        ) : (
          items.map((item) => (
            <div
              key={`${item.kind}-${item.change.sequence}-${item.change.urn}`}
              className="col-span-6 grid grid-cols-subgrid"
            >
              <span />
              <span />
              <span title={item.change.urn}>{item.change.type}</span>
              <span>{item.change.name}</span>
              <span className="text-haze-lit">{item.kind}</span>
              <span />
            </div>
          ))
        )}
      </CollapsiblePanel>
    </Collapsible>
  );
}
