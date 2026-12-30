import { Terminal } from "lucide-react";
import { useCallback, useState } from "react";

import { CliSetupSteps, CliToolTabs, type CliTool } from "@/components/console/CliSetupGuide";
import { WorkspaceExplorer } from "@/components/console/WorkspaceExplorer";
import { useShell } from "@/components/shell/AppShell";

export {
  compareWorkspace,
  hasMultipleKinds,
  isActiveUpdate,
  isFailedUpdate,
  lastUpdateVersionLabel,
  matchesFilter,
  matchesSearch,
  runningIndicatorLabel,
  StacksTable,
  StacksTableSkeleton,
  summarizeStacks,
  useScopedPage,
} from "@/components/console/StacksTable";

export function HomePage() {
  const { selectedOrg, setSelectedOrg } = useShell();
  const clearMissingOrg = useCallback(() => setSelectedOrg(null), [setSelectedOrg]);
  return (
    <WorkspaceExplorer
      org={selectedOrg}
      onOrgNotFound={clearMissingOrg}
      emptyState={<FirstRunOnboarding org={selectedOrg} />}
    />
  );
}

export function FirstRunOnboarding({ org = null }: { org?: string | null }) {
  const [tool, setTool] = useState<CliTool>("pulumi");

  return (
    <div className="mx-auto flex w-full max-w-2xl flex-col gap-4">
      <header className="overflow-clip rounded-xl border bg-card">
        <div className="bg-linear-to-br from-primary/9 via-transparent to-transparent px-4 py-4 sm:px-6">
          <div className="flex min-w-0 items-center gap-3">
            <span className="grid size-9 shrink-0 place-items-center rounded-xl bg-primary/12 text-primary">
              <Terminal size={18} aria-hidden="true" />
            </span>
            <h1 className="min-w-0 text-2xl leading-tight font-semibold tracking-tight">
              Connect your CLI
            </h1>
          </div>
          <p className="mt-2 text-sm text-muted-foreground">
            Run one stack or workspace against this backend and it will appear here.
          </p>
          <CliToolTabs value={tool} onValueChange={setTool} className="mt-3" />
        </div>
      </header>
      <CliSetupSteps tool={tool} org={org} />
    </div>
  );
}
