import { useMemo } from "react";

import { classifyOutputChange } from "@/components/run/change-diff";
import { alignedLabelWidth, PropertyDiffRow } from "@/components/run/PropertyDiffTable";
import type { RunOutputChange } from "@/lib/api";
import { cn } from "@/lib/utils";

export function RunOutputsCard({
  outputs,
  live,
  spaced,
}: {
  outputs: RunOutputChange[];
  live: boolean;
  spaced: boolean;
}) {
  const rows = useMemo(
    () =>
      outputs.map((output) => ({
        key: output.key,
        view: classifyOutputChange(output),
      })),
    [outputs],
  );
  const labelWidth = alignedLabelWidth(rows.map((row) => row.key));

  return (
    <section aria-label="Stack outputs" className={cn(spaced && "mt-5")}>
      <h2 className="font-semibold">Outputs:</h2>
      {rows.length === 0 && live ? (
        <div className="text-haze-lit">{"    Outputs are recorded when the run finishes."}</div>
      ) : (
        <div className="pl-[2ch]">
          {rows.map((row) => (
            <PropertyDiffRow
              key={row.key}
              label={row.key}
              view={row.view}
              labelWidth={labelWidth}
              resourceLabel="stack output"
            />
          ))}
        </div>
      )}
    </section>
  );
}
