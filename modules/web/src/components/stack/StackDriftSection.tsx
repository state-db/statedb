import { useQuery } from "@tanstack/react-query";
import { Button } from "@ui-sdk/react/button";
import { ArrowUpRight } from "lucide-react";
import { useId } from "react";

import { SdkLoadError, SdkSkeleton, SdkTimestamp, SdkToneBadge } from "@/components/sdk/controls";
import { focusRing } from "@/components/sdk/styles";
import { DriftCallout } from "@/components/stack/drift";
import { workspaceKindRules } from "@/components/stack/workspace-kind";
import { api, type DriftStatus, type StackDetail } from "@/lib/api";
import { cn } from "@/lib/utils";

/**
 * The stack's drift from its latest check, which runs in CI with the user's credentials: what it
 * found changed outside the tool, and a link to the check's run.
 */
export function StackDriftSection({ detail, drift, canInspect, onInspect }: {
  detail: StackDetail;
  drift: DriftStatus;
  canInspect: (urn: string) => boolean;
  onInspect: (urn: string) => void;
}) {
  const headingId = useId();
  const rules = workspaceKindRules(detail.kind);
  const path = rules.pathProject(detail.project);
  const found = drift.resources + drift.outputs > 0;
  const expired = drift.status === "unknown" && drift.checkedAt !== null;
  const query = useQuery({
    queryKey: ["workspace-drift", detail.org, path, detail.name, drift.checkId],
    queryFn: () => api.workspaces.drift(detail.org, path, detail.name),
    // An expired check needs the window length for its message.
    enabled: found || expired,
  });

  const days = query.data ? Math.round(query.data.windowSeconds / 86_400) : null;
  // An expired check's findings stay listed, though its status no longer counts them.
  const findings = query.data && query.data.resources.length + query.data.outputs.length > 0 ? query.data : null;
  return (
    <section aria-labelledby={headingId} className="mb-4 flex flex-col gap-3 rounded-xl border bg-card p-4">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5">
        <h2 id={headingId} className="text-sm font-semibold">Drift</h2>
        {drift.checkedAt && (
          <span className="text-xs text-muted-foreground">
            Checked <SdkTimestamp value={drift.checkedAt} />
          </span>
        )}
        {drift.checkId && (
          <Button
            render={rules.runLink(detail.org, detail.project, detail.name, {
              id: drift.checkId,
              version: drift.checkVersion,
            })}
            aria-label={`Open latest drift check of ${detail.name}`}
            className={cn(
              "inline-flex items-center gap-1 rounded text-xs font-semibold text-primary hover:underline",
              focusRing,
            )}
          >
            Latest drift check
            <ArrowUpRight size={13} aria-hidden="true" />
          </Button>
        )}
      </div>

      {drift.status === "unknown" && (
        <p className="text-xs text-muted-foreground">
          {drift.checkedAt
            ? `The latest drift check no longer applies${days ? `: it is older than ${days} days, or state was written after it` : ""}. `
            : "No drift check has run. "}
          {rules.driftCheckHint}
        </p>
      )}

      {query.isLoading && <SdkSkeleton className="h-16 w-full" />}
      {query.error && (
        <SdkLoadError
          title="Could not load drift"
          error={query.error}
          retryLabel="Retry loading drift"
          onRetry={() => void query.refetch()}
        />
      )}
      {findings && (
        <>
          <DriftCallout resources={findings.resources} rules={rules} showResources={false} />
          {findings.resources.length > 0 && (
            <ul aria-label="Drifted resources" className="flex min-w-0 flex-col divide-y divide-border/60 rounded-lg border">
              {findings.resources.map((resource) => (
                <li key={resource.urn} className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 px-3 py-2 text-xs">
                  <SdkToneBadge tone={resource.op === "delete" ? "destructive" : "warning"} className="font-mono">
                    {resource.op === "delete" ? "deleted" : "changed"}
                  </SdkToneBadge>
                  {canInspect(resource.urn) ? (
                    <Button
                      aria-label={`Inspect drifted resource ${resource.name || resource.urn} (${resource.type})`}
                      className={cn("min-w-0 break-all rounded-sm text-left font-mono font-medium text-primary hover:underline", focusRing)}
                      onClick={() => onInspect(resource.urn)}
                    >
                      {resource.name || resource.urn}
                    </Button>
                  ) : (
                    <span className="min-w-0 break-all font-mono font-medium">{resource.name || resource.urn}</span>
                  )}
                  <span className="min-w-0 break-all font-mono text-muted-foreground">{resource.type}</span>
                  {resource.stateful && <SdkToneBadge tone="destructive">stateful</SdkToneBadge>}
                  {resource.paths.length > 0 && (
                    <span className="min-w-0 basis-full break-all font-mono text-muted-foreground">
                      {resource.paths.join(", ")}
                    </span>
                  )}
                </li>
              ))}
            </ul>
          )}
          {findings.outputs.length > 0 && (
            <p className="text-xs">
              <span className="font-medium">Outputs changed:</span>{" "}
              <span className="font-mono">{findings.outputs.map((output) => output.name).join(", ")}</span>
            </p>
          )}
          {findings.truncated && (
            <p className="text-xs text-muted-foreground">
              The check is too long to list in full; open it for every change.
            </p>
          )}
        </>
      )}
    </section>
  );
}
