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
}: {
  unchanged: RunResourceChange[];
  activity: RunResourceChange[];
  query: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  page: number;
  onPageChange: (page: number) => void;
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
      className="overflow-hidden rounded-xl border bg-card"
    >
      <CollapsibleTrigger
        aria-label={open ? "Hide unchanged resources" : "Show unchanged resources"}
        className={cn(
          "flex w-full cursor-pointer items-center justify-between gap-3 px-4 py-2.5 text-left transition-colors hover:bg-accent/40 data-open:[&_[data-chevron]]:rotate-90",
          focusRing,
        )}
      >
        <div className="flex min-w-0 items-center gap-2.5">
          <ChevronRight
            data-chevron=""
            className="size-3.5 shrink-0 text-muted-foreground transition-transform duration-150"
            aria-hidden="true"
          />
          <span className="truncate text-sm font-medium text-foreground">
            {needle ? (
              <>
                {filtered.length.toLocaleString()} of {allItems.length.toLocaleString()}{" "}
                {unchanged.length > 0 ? "unchanged" : "refreshed without changes"}
              </>
            ) : unchanged.length > 0 ? (
              <>
                {unchanged.length.toLocaleString()} unchanged
                {activity.length > 0 && (
                  <span className="font-normal text-muted-foreground">
                    {" "}
                    · {activity.length.toLocaleString()} refreshed without changes
                  </span>
                )}
              </>
            ) : (
              <>{activity.length.toLocaleString()} refreshed without changes</>
            )}
          </span>
        </div>

        <span className="shrink-0 text-xs text-muted-foreground">{open ? "Hide" : "Show"}</span>
      </CollapsibleTrigger>

      <CollapsiblePanel>
        <div className="border-t">
          {filtered.length === 0 ? (
            <p className="px-4 py-3 text-xs text-muted-foreground">
              No unchanged resources match.
            </p>
          ) : (
            <>
              <ul className="divide-y divide-border/70">
                {pageItems.map((item) => (
                  <li
                    key={`${item.kind}-${item.change.sequence}-${item.change.urn}`}
                    className="flex items-center justify-between gap-3 px-4 py-2"
                  >
                    <div className="min-w-0">
                      <span className="block truncate text-sm font-medium text-foreground">
                        {item.change.name}
                      </span>
                      <span
                        className="block truncate font-mono text-xs text-muted-foreground"
                        title={item.change.urn}
                      >
                        {item.change.type}
                      </span>
                    </div>
                    <span className="shrink-0 text-xs text-muted-foreground">{item.kind}</span>
                  </li>
                ))}
              </ul>

              {pageCount > 1 && (
                <div className="border-t px-4 py-2">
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
        </div>
      </CollapsiblePanel>
    </Collapsible>
  );
}
