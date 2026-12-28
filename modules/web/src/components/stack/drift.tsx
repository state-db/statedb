import { SdkCallout, SdkToneBadge } from "@/components/sdk/controls";
import type { WorkspaceKindRules } from "@/components/stack/workspace-kind";
import type { DriftStatus, DriftedResource } from "@/lib/api";
import { cn } from "@/lib/utils";

/** "Drifted (3 resources)", "In sync", or "Drift unknown". */
export function driftLabel(drift: DriftStatus): string {
  if (drift.status === "in-sync") return "In sync";
  if (drift.status === "unknown") return "Drift unknown";
  const parts: string[] = [];
  if (drift.resources > 0) parts.push(`${drift.resources} ${drift.resources === 1 ? "resource" : "resources"}`);
  if (drift.outputs > 0) parts.push(`${drift.outputs} ${drift.outputs === 1 ? "output" : "outputs"}`);
  return parts.length > 0 ? `Drifted (${parts.join(", ")})` : "Drifted";
}

export function isDrifted(drift: DriftStatus | undefined): boolean {
  return drift?.status === "drifted";
}

const driftTone = {
  "in-sync": "success",
  drifted: "warning",
  unknown: "outline",
} as const;

/** The stack's drift; `compact` shows only drift, as a short badge for list rows. */
export function DriftBadge({
  drift,
  compact = false,
  className,
}: {
  drift: DriftStatus | undefined;
  compact?: boolean;
  className?: string;
}) {
  if (!drift) return null;
  if (compact) {
    if (!isDrifted(drift)) return null;
    return (
      <SdkToneBadge tone="warning" className={cn("px-1.5 py-0 text-[10px]", className)}>
        drifted
      </SdkToneBadge>
    );
  }
  return (
    <SdkToneBadge tone={driftTone[drift.status]} className={className}>
      {driftLabel(drift)}
    </SdkToneBadge>
  );
}

/**
 * Names what a drift check found changed outside the tool before its change list; drift on a
 * stateful resource is a caution, since the next deployment may revert it. Null when the check found
 * no drifted resource.
 */
export function DriftCallout({
  resources,
  rules,
  showResources = true,
}: {
  showResources?: boolean;
  resources: Pick<DriftedResource, "urn" | "name" | "type" | "stateful">[];
  rules: Pick<WorkspaceKindRules, "driftTool" | "applyCommand" | "codeNoun">;
}) {
  if (resources.length === 0) return null;
  const stateful = resources.filter((resource) => resource.stateful);
  const title =
    stateful.length > 0
      ? `Drift on ${stateful.length} stateful ${stateful.length === 1 ? "resource" : "resources"}. The next ${rules.applyCommand} may revert the changes. To keep them, update your ${rules.codeNoun} first.`
      : `${resources.length} ${resources.length === 1 ? "resource" : "resources"} changed outside ${rules.driftTool}`;
  return (
    <SdkCallout tone={stateful.length > 0 ? "destructive" : "warning"} title={title}>
      {showResources && stateful.length > 0 && (
        <ul className="mt-1 flex min-w-0 flex-col gap-1.5">
          {stateful.map((resource) => (
            <li key={resource.urn} className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
              <span className="min-w-0 break-all font-mono text-xs text-foreground">
                {resource.name || resource.urn}
              </span>
              <span className="min-w-0 break-all font-mono text-xs">{resource.type}</span>
              <SdkToneBadge tone="destructive">stateful</SdkToneBadge>
            </li>
          ))}
        </ul>
      )}
    </SdkCallout>
  );
}
