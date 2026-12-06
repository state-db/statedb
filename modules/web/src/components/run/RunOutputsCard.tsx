import { useMemo } from "react";

import { classifyOutputChange } from "@/components/run/change-diff";
import { PropertyDiffRow } from "@/components/run/PropertyDiffTable";
import type { RunOutputChange } from "@/lib/api";

export function RunOutputsCard({
  outputs,
  live,
}: {
  outputs: RunOutputChange[];
  live: boolean;
}) {
  const rows = useMemo(
    () =>
      outputs.map((output) => ({
        key: output.key,
        view: classifyOutputChange(output),
      })),
    [outputs],
  );

  return (
    <section
      aria-label="Stack outputs"
      className="overflow-hidden rounded-xl border bg-card"
    >
      <div className="flex items-center justify-between gap-2 border-b bg-muted/30 px-4 py-2 text-xs font-medium text-muted-foreground">
        <h2>Stack outputs</h2>
        {outputs.length > 0 && (
          <span className="font-mono tabular-nums">{outputs.length} changed</span>
        )}
      </div>

      <div className="px-4 py-1">
        {rows.length === 0 && live ? (
          <p className="py-2.5 text-xs text-muted-foreground">
            Outputs are recorded when the run finishes.
          </p>
        ) : (
          <div className="divide-y divide-border/70">
            {rows.map((row) => (
              <PropertyDiffRow key={row.key} label={row.key} view={row.view} />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
