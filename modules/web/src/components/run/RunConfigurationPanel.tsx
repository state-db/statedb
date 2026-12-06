import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { Box, ChevronRight, GitBranch, Monitor, Settings2, SlidersHorizontal } from "lucide-react";
import { useMemo } from "react";

import { SecretBadge } from "@/components/console/SecretBadge";
import { SdkCopyButton, SdkSearchField, SdkToneBadge } from "@/components/sdk/controls";
import { sdkButtonClass } from "@/components/sdk/styles";
import { friendlyKey, isRecord, pickEntries } from "@/components/run/run-model";
import {
  displayValue,
  hasSecretValue,
  isSecretConfig,
  maskConfig,
  sanitizeNestedSecrets,
  SECRET,
  serializeSanitizedJson,
} from "@/components/run/run-values";
import type { RunDetail } from "@/lib/api";

const SOURCE_CONTROL_KEYS = [
  "vcs.kind",
  "vcs.repo",
  "vcs.owner",
  "git.head",
  "git.headName",
  "git.branch",
  "git.dirty",
  "git.author",
  "git.author.email",
  "git.committer",
  "git.committer.email",
];

const EXECUTION_KEYS = [
  "exec.kind",
  "exec.agent",
  "exec.runtime",
  "runtime.name",
  "pulumi.arch",
  "pulumi.version",
];

export function RunConfigurationPanel({
  run,
  search,
  onSearchChange,
}: {
  run: RunDetail;
  search: string;
  onSearchChange: (value: string) => void;
}) {
  const maskedConfig = useMemo(() => maskConfig(run.config), [run.config]);
  const configEntries = useMemo(() => Object.entries(maskedConfig), [maskedConfig]);
  const needle = search.trim().toLowerCase();
  const filteredConfig = useMemo(
    () =>
      needle
        ? configEntries.filter(([key]) => key.toLowerCase().includes(needle))
        : configEntries,
    [configEntries, needle],
  );

  const recordedOutputs = useMemo(
    () => run.changes.outputs.filter((output) => output.newPresent),
    [run.changes.outputs],
  );

  const sanitizedOutputsJson = useMemo(
    () =>
      serializeSanitizedJson(
        Object.fromEntries(
          recordedOutputs.map((output) => [output.key, output.newValue]),
        ),
      ),
    [recordedOutputs],
  );

  const preview = run.version === null;

  return (
    <section aria-label="Run configuration" className="flex flex-col gap-4">
      <div className="grid gap-4 xl:grid-cols-2">
        <div className="flex flex-col overflow-hidden rounded-xl border bg-card">
          <div className="flex flex-wrap items-center justify-between gap-2.5 border-b bg-muted/35 px-4 py-3">
            <div className="flex items-center gap-2">
              <Settings2 size={15} className="text-muted-foreground" aria-hidden="true" />
              <div>
                <h2 className="text-sm font-semibold text-foreground">Stack configuration</h2>
                <p className="text-xs text-muted-foreground">
                  Configuration values captured for this run.
                </p>
              </div>
            </div>
            <SdkSearchField
              label="Find setting key"
              clearLabel="Clear setting query"
              placeholder="Filter by key…"
              value={search}
              onValueChange={onSearchChange}
              className="w-full sm:w-52"
            />
          </div>

          <KeyValueRows
            entries={filteredConfig.map(([key, value]) => ({
              key,
              label: key.includes(":") ? key : friendlyKey(key),
              value,
              raw: run.config[key],
            }))}
            emptyMessage={
              configEntries.length === 0 ? "None recorded" : "No settings match that key."
            }
          />
        </div>

        <div className="flex flex-col overflow-hidden rounded-xl border bg-card">
          <div className="flex items-center gap-2 border-b bg-muted/35 px-4 py-3">
            <SlidersHorizontal size={15} className="text-muted-foreground" aria-hidden="true" />
            <div>
              <h2 className="text-sm font-semibold text-foreground">Update options</h2>
              <p className="text-xs text-muted-foreground">
                Engine options used for this operation.
              </p>
            </div>
          </div>

          <KeyValueRows
            entries={Object.entries(run.options).map(([key, value]) => ({
              key,
              label: key.includes(":") ? key : friendlyKey(key),
              value: isSecretConfig(value) ? SECRET : sanitizeNestedSecrets(value),
              raw: value,
            }))}
            emptyMessage="None recorded"
          />
        </div>
      </div>

      <EnvironmentMetadataCard metadata={run.metadata} />

      {recordedOutputs.length > 0 && (
        <div className="overflow-hidden rounded-xl border bg-card">
          <div className="flex flex-wrap items-center justify-between gap-2.5 border-b bg-muted/35 px-4 py-3">
            <div className="flex items-center gap-2">
              <Box size={15} className="text-muted-foreground" aria-hidden="true" />
              <div>
                <h2 className="text-sm font-semibold text-foreground">
                  {preview ? "Planned stack outputs" : "Recorded stack outputs"}
                </h2>
                <p className="text-xs text-muted-foreground">
                  {preview
                    ? "Outputs reported by the preview stack resource."
                    : "Outputs captured from the stack resource during this run."}
                </p>
              </div>
            </div>
            <SdkCopyButton
              value={sanitizedOutputsJson}
              label="Copy recorded outputs"
              toastMessage="Redacted outputs copied"
            />
          </div>

          <KeyValueRows
            entries={recordedOutputs.map((output) => ({
              key: output.key,
              label: output.key,
              value: isSecretConfig(output.newValue)
                ? SECRET
                : sanitizeNestedSecrets(output.newValue),
              raw: output.newValue,
            }))}
            emptyMessage="None recorded"
          />
        </div>
      )}
    </section>
  );
}

function KeyValueRows({
  entries,
  emptyMessage,
}: {
  entries: { key: string; label: string; value: unknown; raw: unknown }[];
  emptyMessage: string;
}) {
  if (entries.length === 0) {
    return <p className="px-4 py-4 text-xs text-muted-foreground">{emptyMessage}</p>;
  }

  return (
    <dl className="divide-y divide-border/70">
      {entries.map(({ key, label, value, raw }) => {
        const topSecret = value === SECRET || isSecretConfig(raw);
        const nestedSecret = !topSecret && hasSecretValue(raw);
        return (
          <div
            key={key}
            className="grid items-start gap-2 px-4 py-2.5 text-xs sm:grid-cols-[minmax(0,1fr)_minmax(0,1.5fr)] sm:gap-4"
          >
            <dt className="flex flex-wrap items-center gap-1.5 font-mono font-medium text-foreground wrap-anywhere">
              <span>{label}</span>
              {nestedSecret && <SecretBadge />}
            </dt>
            <dd className="min-w-0 font-mono text-xs sm:text-right">
              <PresentedValue value={topSecret ? SECRET : value} />
            </dd>
          </div>
        );
      })}
    </dl>
  );
}

function PresentedValue({ value }: { value: unknown }) {
  if (value === SECRET || isSecretConfig(value)) {
    return <SecretBadge />;
  }
  if (value === null) {
    return <span className="text-muted-foreground">null</span>;
  }
  if (typeof value === "boolean") {
    return <SdkToneBadge tone={value ? "info" : "muted"}>{String(value)}</SdkToneBadge>;
  }
  if (isRecord(value) || Array.isArray(value)) {
    return (
      <pre className="scroll-thin max-h-48 overflow-auto rounded-md border bg-muted/30 p-2.5 text-left whitespace-pre-wrap break-words text-foreground">
        {serializeSanitizedJson(value)}
      </pre>
    );
  }
  return <span className="wrap-anywhere text-foreground">{displayValue(value)}</span>;
}

function EnvironmentMetadataCard({ metadata }: { metadata: Record<string, unknown> }) {
  const environment = isRecord(metadata.environment) ? metadata.environment : {};
  const source = pickEntries(environment, SOURCE_CONTROL_KEYS);
  const execution = pickEntries(environment, EXECUTION_KEYS);

  const otherTopLevel = Object.fromEntries(
    Object.entries(metadata).filter(([key]) => key !== "environment" && key !== "message"),
  );
  const remainingEnvironment = Object.fromEntries(
    Object.entries(environment).filter(([key]) => !(key in source) && !(key in execution)),
  );

  const hasAdditional =
    Object.keys(otherTopLevel).length > 0 || Object.keys(remainingEnvironment).length > 0;

  const additionalPayload: Record<string, unknown> = {};
  if (Object.keys(otherTopLevel).length > 0) {
    additionalPayload.metadata = sanitizeNestedSecrets(otherTopLevel);
  }
  if (Object.keys(remainingEnvironment).length > 0) {
    additionalPayload.environment = sanitizeNestedSecrets(remainingEnvironment);
  }

  return (
    <div className="overflow-hidden rounded-xl border bg-card">
      <div className="flex items-center gap-2 border-b bg-muted/35 px-4 py-3">
        <Monitor size={15} className="text-muted-foreground" aria-hidden="true" />
        <div>
          <h2 className="text-sm font-semibold text-foreground">Run environment</h2>
          <p className="text-xs text-muted-foreground">
            Source-control and execution context reported by the Pulumi CLI.
          </p>
        </div>
      </div>

      <div className="grid gap-6 p-4 lg:grid-cols-2">
        <MetadataGroup icon={GitBranch} title="Source control" values={source} />
        <MetadataGroup icon={Monitor} title="Execution" values={execution} />
        {hasAdditional && (
          <Collapsible className="lg:col-span-2">
            <CollapsibleTrigger
              className={sdkButtonClass("ghost", "xs", "data-open:[&_svg]:rotate-90")}
            >
              <ChevronRight size={14} className="transition-transform" aria-hidden="true" />
              Reveal additional metadata
            </CollapsibleTrigger>
            <CollapsiblePanel>
              <pre className="scroll-thin mt-2 max-h-72 overflow-auto rounded-lg border bg-muted/35 p-3.5 font-mono text-xs whitespace-pre-wrap break-words text-foreground">
                {serializeSanitizedJson(additionalPayload)}
              </pre>
            </CollapsiblePanel>
          </Collapsible>
        )}
      </div>
    </div>
  );
}

function MetadataGroup({
  icon: Icon,
  title,
  values,
}: {
  icon: typeof Monitor;
  title: string;
  values: Record<string, unknown>;
}) {
  const entries = Object.entries(values);
  return (
    <section className="flex min-w-0 flex-col gap-2.5">
      <h3 className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
        <Icon size={14} className="text-muted-foreground" aria-hidden="true" />
        {title}
      </h3>
      {entries.length === 0 ? (
        <p className="text-xs text-muted-foreground">Not reported</p>
      ) : (
        <dl className="divide-y divide-border/60 rounded-lg border bg-background/40 text-xs">
          {entries.map(([key, value]) => {
            const safe = isSecretConfig(value) ? "[secret]" : displayValue(value);
            return (
              <div
                key={key}
                className="grid items-baseline gap-2 px-3 py-2 sm:grid-cols-[minmax(7rem,auto)_minmax(0,1fr)]"
              >
                <dt className="text-muted-foreground">{friendlyKey(key)}</dt>
                <dd className="truncate font-mono text-foreground sm:text-right" title={safe}>
                  {isSecretConfig(value) ? <SecretBadge /> : safe}
                </dd>
              </div>
            );
          })}
        </dl>
      )}
    </section>
  );
}
