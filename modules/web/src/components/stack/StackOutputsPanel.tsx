import { useMemo, useState } from "react";
import { Button } from "@ui-sdk/react/button";
import {
  Collapsible,
  CollapsiblePanel,
  CollapsibleTrigger,
} from "@ui-sdk/react/collapsible";
import { Box, ChevronRight, Copy, EyeOff, Terminal } from "lucide-react";
import { toast } from "@ui-sdk/react/toast";

import { EmptyState } from "@/components/console/EmptyState";
import { SecretBadge } from "@/components/console/SecretBadge";
import {
  SdkCopyButton,
  SdkSearchField,
  SdkSegmentedTabs,
} from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import {
  containsSecret,
  maskSecrets,
  pluralize,
  serializeOutput,
} from "@/components/stack/stack-model";
import { capitalize } from "@/components/stack/workspace-kind";
import type { PulumiValue } from "@/lib/api";
import { isPulumiSecret } from "@/lib/pulumi-secrets";

type OutputFilter = "all" | "plaintext" | "secrets";

const PULUMI_SECRETS_CMD = "pulumi stack output --show-secrets";

export function StackOutputsPanel({
  outputs,
  secretsCommand = PULUMI_SECRETS_CMD,
  noun = "stack",
  emptyHint = "Export values with pulumi.export(...).",
}: {
  outputs: Record<string, PulumiValue>;
  /** CLI command that prints secret outputs in plaintext. */
  secretsCommand?: string;
  /** What the console calls the thing that has the outputs. */
  noun?: string;
  emptyHint?: string;
}) {
  const [search, setSearch] = useState("");
  const [visibility, setVisibility] = useState<OutputFilter>("all");

  const entries = useMemo(
    () => Object.entries(outputs).sort(([left], [right]) => left.localeCompare(right)),
    [outputs],
  );
  const secretCount = useMemo(
    () => entries.filter(([, value]) => containsSecret(value)).length,
    [entries],
  );
  const plaintextCount = entries.length - secretCount;

  const needle = search.trim().toLowerCase();
  const visible = useMemo(
    () =>
      entries.filter(([key, value]) => {
        const isSecret = containsSecret(value);
        if (visibility === "secrets" && !isSecret) return false;
        if (visibility === "plaintext" && isSecret) return false;
        if (!needle) return true;
        return (
          key.toLowerCase().includes(needle) ||
          (!isSecret && serializeOutput(value).toLowerCase().includes(needle))
        );
      }),
    [entries, needle, visibility],
  );

  async function copyOutputsJson() {
    const masked = Object.fromEntries(
      entries.map(([key, value]) => [key, maskSecrets(value)]),
    );
    try {
      await navigator.clipboard.writeText(JSON.stringify(masked, null, 2));
      toast.success("Redacted outputs copied as JSON");
    } catch {
      toast.error("Could not copy outputs");
    }
  }

  return (
    <section aria-label={`${capitalize(noun)} outputs`} className="flex flex-col gap-3.5">
      {entries.length === 0 ? (
        <EmptyState
          icon={Box}
          title={`This ${noun} has no outputs`}
          description={emptyHint}
        />
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-2.5">
            <div className="flex flex-wrap items-center gap-2">
              <SdkSearchField
                label="Search outputs"
                clearLabel="Clear output search"
                placeholder="Filter outputs by key or value…"
                value={search}
                onValueChange={setSearch}
                className="w-64"
              />
              {secretCount > 0 && plaintextCount > 0 && (
                <SdkSegmentedTabs<OutputFilter>
                  label="Filter outputs by visibility"
                  value={visibility}
                  onValueChange={setVisibility}
                  options={[
                    { value: "all", label: `All (${entries.length})` },
                    { value: "plaintext", label: `Plaintext (${plaintextCount})` },
                    { value: "secrets", label: `Secrets (${secretCount})` },
                  ]}
                />
              )}
            </div>

            <div className="flex items-center gap-3">
              <span className="text-xs text-muted-foreground tabular-nums">
                {visible.length.toLocaleString()} of {entries.length.toLocaleString()}{" "}
                {pluralize("output", entries.length)}
              </span>
              <Button
                onClick={copyOutputsJson}
                className={sdkButtonClass("outline", "xs")}
              >
                <Copy className="size-3" aria-hidden="true" />
                Copy redacted JSON
              </Button>
            </div>
          </div>

          {visible.length === 0 ? (
            <EmptyState
              icon={Box}
              title="No outputs match"
              description="Try a different output key or clear the active filter."
              action={
                <Button
                  onClick={() => {
                    setSearch("");
                    setVisibility("all");
                  }}
                  className={sdkButtonClass("outline", "sm")}
                >
                  Reset output filters
                </Button>
              }
            />
          ) : (
            <div className="overflow-hidden rounded-xl border border-border bg-card">
              <div className="hidden grid-cols-[minmax(0,1fr)_minmax(0,2fr)] sm:grid gap-4 border-b border-border bg-muted/45 px-4 py-2 text-[11px] font-semibold uppercase tracking-wider text-muted-foreground">
                <span>Key</span>
                <span>Value</span>
              </div>
              <div className="divide-y divide-border/70">
                {visible.map(([key, value]) => (
                  <div
                    key={key}
                    className="grid items-center gap-3 px-4 py-2.5 text-xs transition-colors hover:bg-accent/30 sm:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]"
                  >
                    <span className="truncate font-mono font-medium text-foreground" title={key}>
                      {key}
                    </span>
                    <div className="min-w-0">
                      <OutputValue keyName={key} value={value} />
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </>
      )}
      {secretCount > 0 && (
        <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-xl border border-border bg-card/70 px-4 py-2.5 text-xs">
          <div className="flex min-w-0 flex-wrap items-center gap-2 text-muted-foreground">
            <EyeOff className="size-3.5 shrink-0 text-warning" aria-hidden="true" />
            <span>Read secret outputs locally with</span>
            <code className="inline-flex items-center gap-1 rounded bg-muted px-1.5 py-0.5 font-mono text-[11px] text-foreground">
              <Terminal className="size-3 text-muted-foreground" aria-hidden="true" />
              {secretsCommand}
            </code>
          </div>
          <SdkCopyButton
            value={secretsCommand}
            label="Copy secret output command"
            toastMessage="CLI command copied"
            className="size-7"
          />
        </div>
      )}
    </section>
  );
}

function OutputValue({ keyName, value }: { keyName: string; value: PulumiValue }) {
  if (isPulumiSecret(value)) return <SecretBadge />;

  if (value !== null && typeof value === "object") {
    const redacted = maskSecrets(value) as PulumiValue;
    const raw = serializeOutput(redacted);
    return (
      <Collapsible>
        <div className="flex items-center gap-1.5">
          <CollapsibleTrigger
            aria-label={`Show JSON for ${keyName}`}
            className={sdkButtonClass(
              "outline",
              "xs",
              "gap-1 font-mono data-open:[&_svg]:rotate-90",
            )}
          >
            <ChevronRight className="size-3 transition-transform duration-150" aria-hidden="true" />
            JSON {Array.isArray(value) ? `[${value.length}]` : `{${Object.keys(value).length}}`}
          </CollapsibleTrigger>
          {containsSecret(value) && <SecretBadge />}
          <SdkCopyButton value={raw} label={`Copy ${keyName} JSON`} className="size-6" />
        </div>
        <CollapsiblePanel>
          <pre className="scroll-thin mt-2 max-h-80 overflow-auto whitespace-pre rounded-lg border border-border bg-muted/35 p-3 font-mono text-xs leading-relaxed text-foreground">
            <code>{JSON.stringify(redacted, null, 2)}</code>
          </pre>
        </CollapsiblePanel>
      </Collapsible>
    );
  }

  const raw = serializeOutput(value);
  return (
    <div className="flex min-w-0 items-center gap-1.5">
      <code className="min-w-0 flex-1 truncate font-mono text-xs text-foreground" title={raw}>
        {raw}
      </code>
      <SdkCopyButton value={raw} label={`Copy ${keyName} output`} className="size-6 shrink-0" />
    </div>
  );
}
