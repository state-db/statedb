import { Link, useLocation } from "@tanstack/react-router";
import { Button } from "@ui-sdk/react/button";
import {
  Drawer,
  DrawerBackdrop,
  DrawerClose,
  DrawerContent,
  DrawerDescription,
  DrawerTitle,
  DrawerTrigger,
} from "@ui-sdk/react/drawer";
import { ArrowUpRight, Terminal, X } from "lucide-react";
import { useState, type ReactNode } from "react";

import { SdkCopyButton, SdkSegmentedTabs } from "@/components/sdk/controls";
import {
  sdkButtonClass,
  sdkDrawerBackdropClass,
  sdkDrawerContentRightClass,
  sdkSegmentedClass,
} from "@/components/sdk/styles";
import { terraformCloudBlock } from "@/components/stack/stack-model";
import { useCliEndpoints } from "@/hooks/useCliEndpoints";
import { cn } from "@/lib/utils";

export type CliTool = "pulumi" | "terraform";

export function CliToolTabs({
  value,
  onValueChange,
  className,
}: {
  value: CliTool;
  onValueChange: (tool: CliTool) => void;
  className?: string;
}) {
  return (
    <SdkSegmentedTabs
      label="Choose your tool"
      value={value}
      onValueChange={onValueChange}
      options={[
        { value: "pulumi", label: "Pulumi" },
        { value: "terraform", label: "Terraform or OpenTofu" },
      ]}
      className={cn(sdkSegmentedClass, className)}
    />
  );
}

/** The console header's help button; opens the setup steps from any page. */
export function CliHelpDrawer({ org }: { org: string | null }) {
  const { pathname } = useLocation();
  const [tool, setTool] = useState<CliTool>("pulumi");
  // Following the tokens link closes the drawer.
  const [openedAt, setOpenedAt] = useState<string | null>(null);
  return (
    <Drawer side="right" open={openedAt === pathname} onOpenChange={(open) => setOpenedAt(open ? pathname : null)}>
      <DrawerTrigger aria-label="Show CLI setup" title="CLI setup" className={sdkButtonClass("ghost", "icon")}>
        <Terminal size={18} aria-hidden="true" />
      </DrawerTrigger>
      <DrawerBackdrop className={sdkDrawerBackdropClass} />
      <DrawerContent className={cn(sdkDrawerContentRightClass, "w-[min(36rem,94vw)]")}>
        <div className="flex items-start gap-3 border-b px-4 py-4 sm:px-6">
          <div className="min-w-0 flex-1">
            <DrawerTitle className="text-lg font-semibold tracking-tight">Connect a CLI</DrawerTitle>
            <DrawerDescription className="mt-1 text-sm text-muted-foreground">
              Point Pulumi, Terraform or OpenTofu at this statedb instance.
            </DrawerDescription>
          </div>
          <DrawerClose aria-label="Close CLI setup" className={sdkButtonClass("ghost", "icon")}>
            <X size={16} aria-hidden="true" />
          </DrawerClose>
        </div>
        <div className="flex min-h-0 flex-1 flex-col gap-4 overflow-auto px-4 py-4 sm:px-6">
          <CliToolTabs value={tool} onValueChange={setTool} className="self-start" />
          <CliSetupSteps tool={tool} org={org} />
        </div>
      </DrawerContent>
    </Drawer>
  );
}

/** Numbered steps that connect the chosen CLI to this statedb instance. */
export function CliSetupSteps({
  tool,
  org,
  className,
}: {
  tool: CliTool;
  org: string | null;
  className?: string;
}) {
  const { pulumiUrl, host } = useCliEndpoints();
  const listClass = cn("divide-y rounded-xl border bg-card", className);

  if (tool === "pulumi") {
    return (
      <ol aria-label="Pulumi setup steps" className={listClass}>
        <SetupStep
          step={1}
          title="Add statedb to your shell profile"
          description="Add these lines to ~/.zshrc or ~/.bashrc, then open a new shell. Pulumi uses statedb as its backend and prints links to this console."
        >
          <ConfigBlock
            config={`export PULUMI_BACKEND_URL=${pulumiUrl}\nexport PULUMI_CONSOLE_DOMAIN=${host}`}
            copyLabel="Copy shell profile lines"
          />
        </SetupStep>
        <SetupStep
          step={2}
          title="Log in"
          description="The CLI opens a browser to create a token. You can also create one on the tokens page."
        >
          <div className="flex flex-col items-start gap-2.5">
            <CommandBlock command="pulumi login" copyLabel="Copy login command" className="self-stretch" />
            <TokensButton />
          </div>
        </SetupStep>
        <SetupStep step={3} title="Create or update a stack">
          <CommandBlock command="pulumi up" copyLabel="Copy pulumi up command" />
        </SetupStep>
      </ol>
    );
  }

  return (
    <ol aria-label="Terraform setup steps" className={listClass}>
      <SetupStep
        step={1}
        title="Log in"
        description="The CLI opens the tokens page; create a token there and paste it. Use tofu login for OpenTofu."
      >
        <CommandBlock command={`terraform login ${host}`} copyLabel="Copy terraform login command" />
      </SetupStep>
      <SetupStep
        step={2}
        title="Add a cloud block"
        description="Name the workspace; statedb creates it, and its project, on first use."
      >
        <ConfigBlock
          config={terraformCloudBlock({ org: org ?? "your-org", project: "default", name: "network-prod" }, host)}
          copyLabel="Copy cloud block"
        />
      </SetupStep>
      <SetupStep step={3} title="Initialize and apply">
        <CommandBlock command="terraform init && terraform apply" copyLabel="Copy terraform init command" />
      </SetupStep>
    </ol>
  );
}

function TokensButton() {
  return (
    <Button render={<Link to="/console/account/tokens" />} className={sdkButtonClass("outline", "sm")}>
      Open tokens
      <ArrowUpRight size={13} aria-hidden="true" />
    </Button>
  );
}

function ConfigBlock({ config, copyLabel }: { config: string; copyLabel: string }) {
  return (
    <div className="flex items-start gap-2 rounded-lg border border-shelf bg-abyss py-1.5 pr-1.5 pl-3 text-mist">
      <pre className="scroll-thin min-w-0 flex-1 overflow-x-auto py-1 font-mono text-xs leading-5">{config}</pre>
      <SdkCopyButton value={config} label={copyLabel} className="text-haze-lit hover:bg-shelf hover:text-mist" />
    </div>
  );
}

function SetupStep({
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

function CommandBlock({ command, copyLabel, className }: { command: string; copyLabel: string; className?: string }) {
  return (
    <div className={cn("flex items-center gap-2 rounded-lg border border-shelf bg-abyss py-1.5 pr-1.5 pl-3 text-mist", className)}>
      <code className="scroll-thin min-w-0 flex-1 overflow-x-auto py-1 font-mono text-xs leading-5 whitespace-pre">
        <span aria-hidden="true" className="text-haze-lit select-none">$ </span>
        {command}
      </code>
      <SdkCopyButton value={command} label={copyLabel} className="text-haze-lit hover:bg-shelf hover:text-mist" />
    </div>
  );
}
