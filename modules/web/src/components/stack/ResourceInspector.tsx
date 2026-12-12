import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { Drawer, DrawerBackdrop, DrawerClose, DrawerContent, DrawerDescription, DrawerTitle } from "@ui-sdk/react/drawer";
import { Tabs, TabsIndicator, TabsList, TabsPanel, TabsTab } from "@ui-sdk/react/tabs";
import { ArrowLeft, ArrowUpRight, ChevronRight, X } from "lucide-react";
import { useId, useMemo, useState } from "react";

import { SecretBadge } from "@/components/console/SecretBadge";
import { SdkCopyButton, SdkOptionSelect, SdkSearchField, SdkTimestamp, SdkToneBadge } from "@/components/sdk/controls";
import {
  sdkButtonClass,
  sdkDrawerBackdropClass,
  sdkDrawerContentRightClass,
  sdkTabsIndicatorClass,
  sdkTabsTabClass,
} from "@/components/sdk/styles";
import {
  buildPropertyRows,
  isInternalPropertyKey,
  maskSecrets,
  pendingDeleteBadgeText,
  pluralize,
  providerUrn,
  resourceControlName,
  resourceName,
  resourceType,
  serializeOutput,
  type MergedPropertyRow,
  type ResourceIdentity,
} from "@/components/stack/stack-model";
import type { PulumiResource, PulumiValue } from "@/lib/api";
import { isPulumiSecret } from "@/lib/pulumi-secrets";
import { cn } from "@/lib/utils";

const closeLabel = "Close resource inspector";

export function PendingDeleteBadge({ identity, className }: { identity?: ResourceIdentity; className?: string }) {
  const text = pendingDeleteBadgeText(identity);
  return text && <SdkToneBadge tone="warning" className={className}>{text}</SdkToneBadge>;
}

export function ResourceInspector({
  resource,
  identities,
  resourcesByUrn,
  dependents,
  previous,
  mode,
  onNavigate,
  onBack,
  onClose,
}: {
  resource: PulumiResource;
  identities: Map<PulumiResource, ResourceIdentity>;
  resourcesByUrn: Map<string, PulumiResource>;
  dependents: PulumiResource[];
  previous?: PulumiResource;
  mode: "pane" | "drawer";
  onNavigate: (target: PulumiResource) => void;
  onBack: () => void;
  onClose: () => void;
}) {
  const headingId = useId();
  const name = resourceName(resource);
  const type = resourceType(resource);
  const drawer = mode === "drawer";
  const headingClass = "wrap-anywhere text-lg font-semibold leading-tight tracking-tight";
  const closeClass = sdkButtonClass("ghost", "icon");
  const title = (
    <div className="border-b bg-card px-4 pt-3.5">
      {previous && (
        <Button onClick={onBack} className={sdkButtonClass("ghost", "xs", "mb-1 -ml-2 max-w-full")}>
          <ArrowLeft size={13} aria-hidden="true" />
          <span className="truncate">Back to {resourceName(previous)}</span>
        </Button>
      )}
      <div className="flex items-start justify-between gap-1">
        {drawer
          ? <DrawerTitle className={headingClass}>{name}</DrawerTitle>
          : <h2 id={headingId} className={headingClass}>{name}</h2>}
        {drawer
          ? <DrawerClose aria-label={closeLabel} className={closeClass}><X size={16} aria-hidden="true" /></DrawerClose>
          : <Button onClick={onClose} aria-label={closeLabel} className={closeClass}><X size={16} aria-hidden="true" /></Button>}
      </div>
      {drawer
        ? <DrawerDescription className="pb-3 font-mono text-xs wrap-anywhere text-muted-foreground">{type}</DrawerDescription>
        : <p className="pb-3 font-mono text-xs wrap-anywhere text-muted-foreground">{type}</p>}
      <PendingDeleteBadge identity={identities.get(resource)} className="mb-3" />
    </div>
  );
  const body = (
    <>
      {title}
      <Tabs defaultValue="properties" className="flex min-h-0 flex-1 flex-col">
        <TabsList aria-label="Resource inspector sections" className="relative flex flex-wrap gap-0.5 border-b bg-card px-2">
          <TabsTab value="properties" className={sdkTabsTabClass}>Properties</TabsTab>
          <TabsTab value="relationships" className={sdkTabsTabClass}>Relationships</TabsTab>
          <TabsTab value="identity" className={sdkTabsTabClass}>Identity</TabsTab>
          <TabsIndicator className={sdkTabsIndicatorClass} />
        </TabsList>
        <div className={cn("scroll-thin min-h-0 flex-1 overflow-y-auto", !drawer && "max-h-[min(34rem,56dvh)]")}>
          <TabsPanel value="properties" className="p-3 sm:p-4">
            <ResourceProperties key={identities.get(resource)?.key ?? resource.urn} resource={resource} />
          </TabsPanel>
          <TabsPanel value="relationships" className="space-y-4 p-3 sm:p-4">
            <Relationships
              resource={resource}
              identities={identities}
              dependents={dependents}
              resourcesByUrn={resourcesByUrn}
              onNavigate={onNavigate}
            />
          </TabsPanel>
          <TabsPanel value="identity" className="p-3 sm:p-4">
            <dl className="divide-y rounded-lg border bg-card text-xs">
              <IdentityField label="URN">
                <div className="flex items-start gap-1.5">
                  <code className="flex-1 wrap-anywhere">{resource.urn}</code>
                  <SdkCopyButton value={resource.urn} label="Copy resource URN" />
                </div>
              </IdentityField>
              <IdentityField label="Kind">{resource.custom === false ? "Component" : "Custom resource"}</IdentityField>
              {resource.provider && <IdentityField label="Provider reference"><code className="wrap-anywhere">{resource.provider}</code></IdentityField>}
              <IdentityField label="Created">{resource.created ? <SdkTimestamp value={resource.created} /> : "—"}</IdentityField>
              <IdentityField label="Modified">{resource.modified ? <SdkTimestamp value={resource.modified} /> : "—"}</IdentityField>
            </dl>
          </TabsPanel>
        </div>
      </Tabs>
    </>
  );

  return drawer ? (
    <Drawer side="right" open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DrawerBackdrop className={sdkDrawerBackdropClass} />
      <DrawerContent className={sdkDrawerContentRightClass}>{body}</DrawerContent>
    </Drawer>
  ) : <aside aria-labelledby={headingId} className="flex h-full min-w-0 flex-col">{body}</aside>;
}

function IdentityField({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="grid gap-1 px-3 py-2.5 sm:grid-cols-[7rem_minmax(0,1fr)]">
      <dt className="font-medium text-muted-foreground">{label}</dt>
      <dd className="min-w-0">{children}</dd>
    </div>
  );
}

function Relationships({
  resource,
  identities,
  resourcesByUrn,
  dependents,
  onNavigate,
}: {
  resource: PulumiResource;
  identities: Map<PulumiResource, ResourceIdentity>;
  resourcesByUrn: Map<string, PulumiResource>;
  dependents: PulumiResource[];
  onNavigate: (target: PulumiResource) => void;
}) {
  const references = [
    ...(resource.parent ? [{ kind: "Parent", urn: resource.parent }] : []),
    ...(resource.provider ? [{ kind: "Provider", urn: providerUrn(resource.provider) }] : []),
    ...Array.from(new Set(resource.dependencies)).map((urn) => ({ kind: "Dependency", urn })),
  ];

  if (!references.length && !dependents.length) {
    return <p className="text-sm text-muted-foreground">No relationships recorded.</p>;
  }

  return (
    <>
      {!!references.length && (
        <section aria-label="References">
          <h3 className="mb-2 text-xs font-semibold text-muted-foreground">References</h3>
          <ul className="divide-y rounded-lg border bg-card">
            {references.map(({ kind, urn }) => (
              <li key={`${kind}:${urn}`} className="flex flex-wrap items-center gap-x-2 gap-y-1 px-3 py-2">
                <span className="w-20 shrink-0 text-xs text-muted-foreground">{kind}</span>
                <ResourceReference urn={urn} target={resourcesByUrn.get(urn)} identities={identities} onNavigate={onNavigate} />
              </li>
            ))}
          </ul>
        </section>
      )}
      {!!dependents.length && (
        <section aria-label="Used by">
          <h3 className="mb-2 text-xs font-semibold text-muted-foreground">Used by ({dependents.length})</h3>
          <ul className="divide-y rounded-lg border bg-card">
            {dependents.map((dependent) => (
              <li key={identities.get(dependent)?.key ?? dependent.urn} className="px-3 py-2">
                <ResourceReference urn={dependent.urn} target={dependent} identities={identities} onNavigate={onNavigate} />
              </li>
            ))}
          </ul>
        </section>
      )}
    </>
  );
}

function ResourceReference({
  urn,
  target,
  identities,
  onNavigate,
}: {
  urn: string;
  target?: PulumiResource;
  identities: Map<PulumiResource, ResourceIdentity>;
  onNavigate: (target: PulumiResource) => void;
}) {
  if (!target) return <code className="min-w-0 flex-1 basis-44 wrap-anywhere text-xs text-muted-foreground">{urn}</code>;

  return (
    <Button
      aria-label={`Open ${resourceControlName(target, identities.get(target))}`}
      onClick={() => onNavigate(target)}
      className="inline-flex min-w-0 cursor-pointer items-center gap-1 rounded text-left text-sm font-medium text-primary hover:underline focus-visible:outline-2 focus-visible:outline-ring"
    >
      <span className="wrap-anywhere">{resourceName(target)}</span>
      <ArrowUpRight size={13} className="shrink-0" aria-hidden="true" />
    </Button>
  );
}

type PropertyFilter = "all" | "differs" | "input" | "output";

function ResourceProperties({ resource }: { resource: PulumiResource }) {
  const [search, setSearch] = useState("");
  const [filter, setFilter] = useState<PropertyFilter>("all");
  const rows = useMemo(() => buildPropertyRows(resource.inputs, resource.outputs), [resource.inputs, resource.outputs]);
  const needle = search.trim().toLowerCase();
  const matches = rows.filter((row) => row.key.toLowerCase().includes(needle) && (
    filter === "all" || (filter === "differs" ? row.differs : row.source === filter || row.source === "both")
  ));
  const visible = matches.filter((row) => !isInternalPropertyKey(row.key));
  const internal = matches.filter((row) => isInternalPropertyKey(row.key));
  const differing = rows.filter((row) => row.differs && !isInternalPropertyKey(row.key)).length;

  if (!rows.length) return <p className="text-sm text-muted-foreground">No properties recorded.</p>;

  return (
    <>
      <div className="mb-3 flex flex-wrap gap-2">
        <SdkSearchField
          label="Filter properties"
          clearLabel="Clear property search"
          placeholder="Find a property…"
          value={search}
          onValueChange={setSearch}
          className="min-w-32 flex-1"
        />
        <SdkOptionSelect<PropertyFilter>
          label="Filter properties by source"
          value={filter}
          onValueChange={setFilter}
          options={[
            { value: "all", label: "All properties" },
            { value: "differs", label: `Input differs (${differing})` },
            { value: "input", label: "Has input" },
            { value: "output", label: "Has output" },
          ]}
        />
      </div>
      {matches.length === 0 && <p className="py-2 text-sm text-muted-foreground">No properties match.</p>}
      {!!visible.length && <PropertyRows rows={visible} />}
      {!!internal.length && (
        <Collapsible defaultOpen={Boolean(needle)}>
          <CollapsibleTrigger
            aria-label="Toggle internal properties"
            className={sdkButtonClass("ghost", "xs", "my-2 data-open:[&_svg]:rotate-90")}
          >
            <ChevronRight size={14} aria-hidden="true" />
            {internal.length} internal {pluralize("property", internal.length)}
          </CollapsibleTrigger>
          <CollapsiblePanel><PropertyRows rows={internal} /></CollapsiblePanel>
        </Collapsible>
      )}
    </>
  );
}

function PropertyRows({ rows }: { rows: MergedPropertyRow[] }) {
  return (
    <dl className="divide-y rounded-lg border bg-card">
      {rows.map((row) => (
        <div key={row.key} className="px-3 py-2.5">
          <dt className="mb-1 flex flex-wrap items-baseline gap-x-2 gap-y-1">
            <code className="text-xs font-semibold wrap-anywhere">{row.key}</code>
            <span className={cn("text-xs text-muted-foreground", row.differs && "text-warning")}>
              {row.differs ? "Input differs" : row.source === "both" ? "Input and output" : row.source === "input" ? "Input" : "Output"}
            </span>
          </dt>
          {row.differs ? (
            <dd className="grid min-w-0 gap-2 sm:grid-cols-2">
              <div className="min-w-0 rounded-md border bg-muted/30 px-2 py-1.5">
                <p className="mb-0.5 text-xs text-muted-foreground">Input</p>
                <PropertyValue value={row.inputValue ?? null} label={`${row.key} input`} />
              </div>
              <div className="min-w-0 rounded-md border bg-muted/30 px-2 py-1.5">
                <p className="mb-0.5 text-xs text-muted-foreground">Output</p>
                <PropertyValue value={row.value} label={`${row.key} output`} />
              </div>
            </dd>
          ) : (
            <dd><PropertyValue value={row.value} label={row.key} /></dd>
          )}
        </div>
      ))}
    </dl>
  );
}

function PropertyValue({ value, label }: { value: PulumiValue; label: string }) {
  if (isPulumiSecret(value)) return <SecretBadge />;

  const masked = maskSecrets(value) as PulumiValue;
  const serialized = serializeOutput(masked);
  return (
    <div className="flex min-w-0 items-start gap-1.5">
      <pre className="scroll-thin max-h-40 min-w-0 flex-1 overflow-y-auto whitespace-pre-wrap text-xs wrap-anywhere text-foreground">
        {masked !== null && typeof masked === "object" ? JSON.stringify(masked, null, 2) : serialized}
      </pre>
      <SdkCopyButton value={serialized} label={`Copy ${label} property`} className="size-6 shrink-0" />
    </div>
  );
}
