import { Link } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import { ArrowUpRight, Terminal } from "lucide-react";
import { useState, type ReactNode } from "react";

import { WorkspaceExplorer } from "@/components/console/WorkspaceExplorer";
import { useShell } from "@/components/shell/AppShell";
import { SdkCopyButton, SdkSegmentedTabs } from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import { terraformCloudBlock } from "@/components/stack/stack-model";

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
  const { selectedOrg } = useShell();
  return <WorkspaceExplorer org={selectedOrg} emptyState={<FirstRunOnboarding org={selectedOrg} />} />;
}

type FirstRunTool = "pulumi" | "terraform";

export function FirstRunOnboarding({ org = null }: { org?: string | null }) {
  const [tool, setTool] = useState<FirstRunTool>("pulumi");
  const host =
    typeof window === "undefined" ? "{host}" : window.location.host;
  const origin =
    typeof window === "undefined" ? "https://{host}" : window.location.origin;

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
          <SdkSegmentedTabs
            label="Choose your tool"
            value={tool}
            onValueChange={setTool}
            options={[
              { value: "pulumi", label: "Pulumi" },
              { value: "terraform", label: "Terraform or OpenTofu" },
            ]}
            className="mt-3"
          />
        </div>
      </header>

      {tool === "pulumi" ? (
        <ol aria-label="Pulumi setup steps" className="divide-y rounded-xl border bg-card">
          <OnboardingStep step={1} title="Point Pulumi at statedb">
            <CommandBlock command={`pulumi login ${origin}/pulumi`} copyLabel="Copy login command" />
          </OnboardingStep>
          <OnboardingStep
            step={2}
            title="Get a CLI token"
            description="Create a token here, or use the browser flow the CLI opens automatically."
          >
            <TokensButton />
          </OnboardingStep>
          <OnboardingStep
            step={3}
            title="Enable console permalinks"
            description="Makes pulumi up print links back to this console."
          >
            <CommandBlock
              command={`export PULUMI_CONSOLE_DOMAIN=${host}`}
              copyLabel="Copy console domain export"
            />
          </OnboardingStep>
          <OnboardingStep step={4} title="Create or update a stack">
            <CommandBlock command="pulumi up" copyLabel="Copy pulumi up command" />
          </OnboardingStep>
        </ol>
      ) : (
        <ol aria-label="Terraform setup steps" className="divide-y rounded-xl border bg-card">
          <OnboardingStep
            step={1}
            title="Log in"
            description="The CLI opens the tokens page; create a token there and paste it. Use tofu login for OpenTofu."
          >
            <CommandBlock command={`terraform login ${host}`} copyLabel="Copy terraform login command" />
          </OnboardingStep>
          <OnboardingStep
            step={2}
            title="Add a cloud block"
            description="Name the workspace; statedb creates it, and its project, on first use."
          >
            <ConfigBlock
              config={terraformCloudBlock(
                { org: org ?? "your-org", project: "default", name: "network-prod" },
                host,
              )}
              copyLabel="Copy cloud block"
            />
          </OnboardingStep>
          <OnboardingStep step={3} title="Initialize and apply">
            <CommandBlock command="terraform init && terraform apply" copyLabel="Copy terraform init command" />
          </OnboardingStep>
        </ol>
      )}
    </div>
  );
}

function TokensButton() {
  return (
    <Button
      render={<Link to="/console/account/tokens" />}
      className={sdkButtonClass("outline", "sm")}
    >
      Open tokens
      <ArrowUpRight size={13} aria-hidden="true" />
    </Button>
  );
}

function ConfigBlock({ config, copyLabel }: { config: string; copyLabel: string }) {
  return (
    <div className="flex items-start gap-2 rounded-lg border border-shelf bg-abyss py-1.5 pr-1.5 pl-3 text-mist">
      <pre className="scroll-thin min-w-0 flex-1 overflow-x-auto py-1 font-mono text-xs leading-5">
        {config}
      </pre>
      <SdkCopyButton
        value={config}
        label={copyLabel}
        className="text-haze-lit hover:bg-shelf hover:text-mist"
      />
    </div>
  );
}

function OnboardingStep({
  step,
  title,
  description,
  children,
}: {
  step: number;
  title: string;
  description?: string;
  children: ReactNode;
}) {
  return (
    <li className="grid grid-cols-[1.75rem_minmax(0,1fr)] gap-x-3 px-4 py-4 sm:px-6">
      <span
        aria-hidden="true"
        className="grid size-7 place-items-center rounded-full bg-primary/12 font-mono text-xs font-semibold text-primary"
      >
        {step}
      </span>
      <div className="flex min-w-0 flex-col gap-2.5">
        <div className="pt-0.5">
          <h2 className="text-sm font-semibold">
            <span className="sr-only">Step {step}: </span>
            {title}
          </h2>
          {description && <p className="mt-0.5 text-xs text-muted-foreground">{description}</p>}
        </div>
        <div>{children}</div>
      </div>
    </li>
  );
}

function CommandBlock({ command, copyLabel }: { command: string; copyLabel: string }) {
  return (
    <div className="flex items-center gap-2 rounded-lg border border-shelf bg-abyss py-1.5 pr-1.5 pl-3 text-mist">
      <code className="scroll-thin min-w-0 flex-1 overflow-x-auto py-1 font-mono text-xs leading-5 whitespace-pre">
        <span aria-hidden="true" className="text-haze-lit select-none">$ </span>
        {command}
      </code>
      <SdkCopyButton
        value={command}
        label={copyLabel}
        className="text-haze-lit hover:bg-shelf hover:text-mist"
      />
    </div>
  );
}
