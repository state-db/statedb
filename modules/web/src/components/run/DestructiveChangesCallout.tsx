import {
  destructiveSummary,
  formatDestructiveCounts,
} from "@/components/run/run-model";
import { SdkCallout, SdkToneBadge } from "@/components/sdk/controls";
import type { RunResourceChange } from "@/lib/api";

/** Names a preview's deletes and replacements before its change list; null when it has none. */
export function DestructiveChangesCallout({
  changed,
  tofu,
}: {
  changed: RunResourceChange[];
  tofu: boolean;
}) {
  const summary = destructiveSummary(changed);
  if (!summary) return null;
  const stateful = summary.stateful;
  const noun = tofu ? "plan" : "preview";
  const title =
    stateful > 0
      ? `This ${noun} deletes or replaces ${stateful} stateful ${stateful === 1 ? "resource" : "resources"}. Data in ${stateful === 1 ? "it" : "them"} can be lost; check backups before applying.`
      : summary.deletes + summary.replaces > 0
        ? `This ${noun} deletes or replaces resources`
        : `This ${noun} removes resources from state without deleting them`;
  return (
    <SdkCallout tone={stateful > 0 ? "destructive" : "warning"} title={title}>
      <p className="text-foreground">
        <span className="font-medium">Destructive changes:</span> {formatDestructiveCounts(summary)}
      </p>
      <ul className="mt-2 flex min-w-0 flex-col gap-1.5">
        {summary.items.map(({ change, verb, reasons, moreReasons }) => (
          <li key={change.urn} className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
            <span className="font-medium text-foreground">{verb}</span>
            <span className="min-w-0 break-all font-mono text-xs text-foreground">
              {change.name || change.urn}
            </span>
            <span className="min-w-0 break-all font-mono text-xs">{change.type}</span>
            {change.stateful && <SdkToneBadge tone="destructive">stateful</SdkToneBadge>}
            {reasons.length > 0 && (
              <span className="min-w-0 break-all text-xs">
                forced by{" "}
                <span className="font-mono">{reasons.join(", ")}</span>
                {moreReasons > 0 && `, and ${moreReasons} more`}
              </span>
            )}
          </li>
        ))}
        {summary.more > 0 && <li>and {summary.more} more</li>}
      </ul>
    </SdkCallout>
  );
}
