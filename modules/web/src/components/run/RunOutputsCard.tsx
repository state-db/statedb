import { useMemo } from "react";

import { classifyOutputChange } from "@/components/run/change-diff";
import { alignedLabelWidth, PropertyDiffRow } from "@/components/run/PropertyDiffTable";
import { capitalize } from "@/components/stack/workspace-kind";
import type { RunOutputChange } from "@/lib/api";
import { cn } from "@/lib/utils";

export function RunOutputsCard({
  noun,
  outputs,
  live,
  spaced,
}: {
  noun: string;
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
    <section aria-label={`${capitalize(noun)} outputs`} className={cn(spaced && "mt-5")}>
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
              resourceLabel={`${noun} output`}
            />
          ))}
        </div>
      )}
    </section>
  );
}
