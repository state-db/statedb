import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ChevronRight } from "lucide-react";
import { useMemo } from "react";

import { matchesResourceQuery } from "@/components/run/run-model";
import { SdkPagination } from "@/components/sdk/controls";
import { focusRing } from "@/components/sdk/styles";
import type { RunResourceChange } from "@/lib/api";
import { cn } from "@/lib/utils";

const UNCHANGED_PAGE_SIZE = 50;
const NAME_COLLATOR = new Intl.Collator();

interface BackgroundItem {
  kind: "unchanged" | "refreshed";
  change: RunResourceChange;
}

export function UnchangedResourcesCard({
  unchanged,
  activity,
  query,
  open,
  onOpenChange,
  page,
  onPageChange,
  spaced,
}: {
  unchanged: RunResourceChange[];
  activity: RunResourceChange[];
  query: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  page: number;
  onPageChange: (page: number) => void;
  spaced: boolean;
}) {
  const allItems = useMemo<BackgroundItem[]>(() => {
    const items: BackgroundItem[] = [
      ...unchanged.map((change) => ({ kind: "unchanged" as const, change })),
      ...activity.map((change) => ({ kind: "refreshed" as const, change })),
    ];
    return items.sort(
      (a, b) =>
        NAME_COLLATOR.compare(a.change.name, b.change.name) ||
        a.change.sequence - b.change.sequence,
    );
  }, [activity, unchanged]);

  const needle = query.trim().toLowerCase();
  const filtered = useMemo(
    () => (needle ? allItems.filter((item) => matchesResourceQuery(item.change, needle)) : allItems),
    [allItems, needle],
  );

  const pageCount = Math.max(1, Math.ceil(filtered.length / UNCHANGED_PAGE_SIZE));
  const safePage = Math.min(Math.max(1, page), pageCount);
  const pageItems = useMemo(
    () =>
      filtered.slice(
        (safePage - 1) * UNCHANGED_PAGE_SIZE,
        safePage * UNCHANGED_PAGE_SIZE,
      ),
    [filtered, safePage],
  );

  if (allItems.length === 0) return null;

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
          {needle ? (
            <>
              {filtered.length.toLocaleString()} of {allItems.length.toLocaleString()}{" "}
              {unchanged.length > 0 ? "unchanged" : "refreshed without changes"}
            </>
          ) : unchanged.length > 0 ? (
            <>
              {unchanged.length.toLocaleString()} unchanged
              {activity.length > 0 && (
                <span className="text-haze">
                  {" "}
                  · {activity.length.toLocaleString()} refreshed without changes
                </span>
              )}
            </>
          ) : (
            <>{activity.length.toLocaleString()} refreshed without changes</>
          )}
        </span>
      </CollapsibleTrigger>

      <CollapsiblePanel className="col-span-6 grid grid-cols-subgrid">
        {filtered.length === 0 ? (
          <div className="col-span-5 col-start-2 text-haze-lit">
            {"    No unchanged resources match."}
          </div>
        ) : (
          <>
            {pageItems.map((item) => (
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
            ))}

            {pageCount > 1 && (
              <div className="col-span-5 col-start-2 py-2 font-sans whitespace-normal">
                <SdkPagination
                  label="Unchanged resources pagination"
                  jumpLabel="Jump to unchanged resources page"
                  noun="resources"
                  totalItems={filtered.length}
                  page={safePage}
                  pageCount={pageCount}
                  pageSize={UNCHANGED_PAGE_SIZE}
                  onPageChange={onPageChange}
                />
              </div>
            )}
          </>
        )}
      </CollapsiblePanel>
    </Collapsible>
  );
}
