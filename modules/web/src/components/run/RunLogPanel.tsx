import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import {
  ArrowDown,
  ChevronRight,
  CircleCheck,
  CircleX,
  Info,
  Layers,
  LoaderCircle,
  TriangleAlert,
  type LucideIcon,
} from "lucide-react";
import {
  useEffect,
  useId,
  useMemo,
  useRef,
  type MutableRefObject,
  type ReactNode,
} from "react";

import {
  SdkLoadError,
  SdkSegmentedTabs,
  SdkToneBadge,
  type ToneVariant,
} from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
import {
  diagnosticUrn,
  formatDiffKeys,
  formatEventLine,
  formatSeconds,
  formatSequenceToken,
  isDisplayableDiagnostic,
  isDisplayableMessage,
  operationTone,
  resourceDepth,
  resourceRows,
  sequenceTokenWidth,
  type ResourceDisplayRow,
  type RunEventFeedState,
} from "@/components/run/run-model";
import { displayValue } from "@/components/run/run-values";
import type { RunChanges, RunEvent } from "@/lib/api";
import { cn } from "@/lib/utils";

export type LogOutputMode = "all" | "diagnostics";

export interface RunLogViewState {
  mode: LogOutputMode;
  expandedRows: Record<string, boolean>;
  following: boolean;
}

export function createInitialLogState(live: boolean): RunLogViewState {
  return {
    mode: "all",
    expandedRows: {},
    following: live,
  };
}

type Severity = "error" | "warning" | "info";

const toneText: Record<ToneVariant, string> = {
  success: "text-success",
  warning: "text-warning",
  destructive: "text-destructive",
  replace: "text-replace",
  info: "text-info",
  primary: "text-primary",
  secondary: "text-secondary-foreground",
  outline: "text-muted-foreground",
  muted: "text-muted-foreground",
};

const toneGlyph: Record<ToneVariant, string> = {
  success: "bg-success/12 text-success ring-success/25",
  warning: "bg-warning/12 text-warning ring-warning/30",
  destructive: "bg-destructive/12 text-destructive ring-destructive/30",
  replace: "bg-replace/12 text-replace ring-replace/25",
  info: "bg-info/12 text-info ring-info/25",
  primary: "bg-primary/12 text-primary ring-primary/25",
  secondary: "bg-secondary text-secondary-foreground ring-border",
  outline: "bg-transparent text-muted-foreground ring-border",
  muted: "bg-muted text-muted-foreground ring-border/70",
};

const severityStyles: Record<Severity, { box: string; icon: LucideIcon; iconClass: string }> = {
  error: {
    box: "border-destructive/30 bg-destructive/8",
    icon: CircleX,
    iconClass: "text-destructive",
  },
  warning: {
    box: "border-warning/35 bg-warning/8",
    icon: TriangleAlert,
    iconClass: "text-warning",
  },
  info: { box: "border-border bg-muted/40", icon: Info, iconClass: "text-muted-foreground" },
};

function eventSeverity(event: RunEvent): Severity {
  if (event.kind === "error" || event.severity === "error") return "error";
  if (event.severity === "warning") return "warning";
  return "info";
}

function countSeverities(events: RunEvent[]): { errors: number; warnings: number } {
  let errors = 0;
  let warnings = 0;
  for (const event of events) {
    if (event.kind === "stdout") continue;
    const severity = eventSeverity(event);
    if (severity === "error") errors += 1;
    else if (severity === "warning") warnings += 1;
  }
  return { errors, warnings };
}

function plural(count: number, noun: string): string {
  return `${count.toLocaleString()} ${noun}${count === 1 ? "" : "s"}`;
}

export function RunLogPanel({
  eventFeed,
  changes,
  live,
  preview,
  status,
  state,
  scrollTopRef,
  initializedRef,
  onStateChange,
  onRetryEvents,
}: {
  eventFeed: RunEventFeedState;
  changes: RunChanges;
  live: boolean;
  preview: boolean;
  status: string;
  state: RunLogViewState;
  scrollTopRef: MutableRefObject<number>;
  initializedRef: MutableRefObject<boolean>;
  onStateChange: (updater: (current: RunLogViewState) => RunLogViewState) => void;
  onRetryEvents?: () => void;
}) {
  const viewportRef = useRef<HTMLDivElement>(null);
  const baseId = useId();
  const { events, phase, error } = eventFeed;

  const rows = useMemo(
    () => resourceRows(events, preview, changes),
    [changes, events, preview],
  );
  const seqWidth = useMemo(
    () => sequenceTokenWidth(rows.map((row) => row.sequence)),
    [rows],
  );

  const messages = useMemo(() => events.filter(isDisplayableMessage), [events]);
  const diagnostics = useMemo(() => messages.filter(isDisplayableDiagnostic), [messages]);
  const visibleMessages = state.mode === "diagnostics" ? diagnostics : messages;
  const severityCounts = useMemo(() => countSeverities(diagnostics), [diagnostics]);

  const rowUrns = useMemo(() => new Set(rows.map((row) => row.urn)), [rows]);
  const inlineMessages = useMemo(() => {
    const map = new Map<string, RunEvent[]>();
    for (const event of messages) {
      const urn = diagnosticUrn(event);
      if (urn && rowUrns.has(urn)) {
        const list = map.get(urn);
        if (list) list.push(event);
        else map.set(urn, [event]);
      }
    }
    return map;
  }, [messages, rowUrns]);

  const sectionMessages = useMemo(
    () =>
      state.mode === "diagnostics"
        ? visibleMessages
        : visibleMessages.filter((event) => {
            const urn = diagnosticUrn(event);
            return !(urn && rowUrns.has(urn));
          }),
    [rowUrns, state.mode, visibleMessages],
  );

  const summary = useMemo(
    () => [...events].reverse().find((event) => event.kind === "summary"),
    [events],
  );

  // Restore saved scroll position across tab switches, or start at tail for live runs.
  useEffect(() => {
    const el = viewportRef.current;
    if (!el) return;
    if (!initializedRef.current) {
      initializedRef.current = true;
      if (live) {
        el.scrollTop = el.scrollHeight;
        scrollTopRef.current = el.scrollTop;
      } else {
        el.scrollTop = 0;
        scrollTopRef.current = 0;
      }
      return;
    }
    el.scrollTop = scrollTopRef.current;
  }, [initializedRef, live, scrollTopRef]);

  useEffect(() => {
    const el = viewportRef.current;
    if (!el || !live || !state.following) return;
    el.scrollTop = el.scrollHeight;
    scrollTopRef.current = el.scrollTop;
  }, [events.length, live, scrollTopRef, state.following]);

  function handleScroll() {
    const el = viewportRef.current;
    if (!el) return;
    scrollTopRef.current = el.scrollTop;
    if (!live) return;
    const atBottom = el.scrollTop + el.clientHeight >= el.scrollHeight - 48;
    if (atBottom !== state.following) {
      onStateChange((current) => ({ ...current, following: atBottom }));
    }
  }

  function jumpToBottom() {
    const el = viewportRef.current;
    if (el) {
      el.scrollTop = el.scrollHeight;
      scrollTopRef.current = el.scrollTop;
    }
    if (live && !state.following) {
      onStateChange((current) => ({ ...current, following: true }));
    }
  }

  const showOutputs = state.mode === "all" && changes.outputs.length > 0;
  const isEmptyAll =
    state.mode === "all" &&
    rows.length === 0 &&
    sectionMessages.length === 0 &&
    changes.outputs.length === 0 &&
    !summary;
  const isEmptyDiagnostics = state.mode === "diagnostics" && visibleMessages.length === 0;
  const loading = phase === "loading" && events.length === 0;

  return (
    <section aria-label="Run log" className="flex flex-col gap-3.5">
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-3">
          <SdkSegmentedTabs<LogOutputMode>
            label="Output mode"
            value={state.mode}
            onValueChange={(mode) => onStateChange((current) => ({ ...current, mode }))}
            options={[
              { value: "all", label: "All" },
              { value: "diagnostics", label: "Diagnostics only" },
            ]}
          />
          <div className="flex items-center gap-1.5">
            {severityCounts.errors > 0 && (
              <SdkToneBadge tone="destructive">
                {plural(severityCounts.errors, "error")}
              </SdkToneBadge>
            )}
            {severityCounts.warnings > 0 && (
              <SdkToneBadge tone="warning">
                {plural(severityCounts.warnings, "warning")}
              </SdkToneBadge>
            )}
          </div>
        </div>

        <div className="flex items-center gap-3">
          {live && (
            <span
              className={cn(
                "inline-flex items-center gap-1.5 text-xs",
                state.following ? "text-info" : "text-muted-foreground",
              )}
            >
              <span
                aria-hidden="true"
                className={cn(
                  "size-1.5 rounded-full bg-current",
                  state.following && "animate-pulse",
                )}
              />
              {state.following ? "Following live output" : "Follow paused"}
            </span>
          )}
          <Button onClick={jumpToBottom} className={sdkButtonClass("outline", "sm")}>
            <ArrowDown size={14} aria-hidden="true" />
            Jump to bottom
          </Button>
        </div>
      </div>

      {error !== null && (
        <SdkLoadError
          title="Event updates interrupted"
          error={error}
          retryLabel="Reconnect event stream"
          onRetry={() => onRetryEvents?.()}
        />
      )}

      <div className="overflow-hidden rounded-xl border bg-card">
        <div
          ref={viewportRef}
          role="region"
          aria-label="Run log output"
          tabIndex={0}
          onScroll={handleScroll}
          className={cn(
            "scroll-thin max-h-[min(40rem,72vh)] overflow-y-auto overscroll-contain",
            focusRing,
          )}
        >
          {loading && <LogNotice icon={LoaderCircle} spin>Loading run events…</LogNotice>}

          {state.mode === "all" && rows.length > 0 && (
            <LogSection
              title="Resources"
              count={plural(rows.length, preview ? "planned step" : "step")}
            >
              <ul className="divide-y divide-border/60">
                {rows.map((row) => {
                  const rowMessages = inlineMessages.get(row.urn) ?? [];
                  const hasError = rowMessages.some(
                    (event) => eventSeverity(event) === "error",
                  );
                  return (
                    <ResourceLogRow
                      key={`${row.urn}-${row.op}`}
                      row={row}
                      depth={resourceDepth(row, rows)}
                      pending={live && !row.done}
                      preview={preview}
                      token={formatSequenceToken("E", row.sequence, seqWidth)}
                      descId={`${baseId}-trace-${row.sequence}`}
                      messages={rowMessages}
                      expanded={state.expandedRows[row.urn] ?? (row.failed || hasError)}
                      onExpandedChange={(open) =>
                        onStateChange((current) => ({
                          ...current,
                          expandedRows: { ...current.expandedRows, [row.urn]: open },
                        }))
                      }
                    />
                  );
                })}
              </ul>
            </LogSection>
          )}

          {sectionMessages.length > 0 && (
            <LogSection
              title={state.mode === "all" ? "Program output and stack diagnostics" : "Diagnostics"}
              count={plural(sectionMessages.length, "message")}
            >
              <DiagnosticOutput events={sectionMessages} rows={rows} preview={preview} />
            </LogSection>
          )}

          {showOutputs && (
            <LogSection title="Outputs" count={plural(changes.outputs.length, "value")}>
              <OutputList outputs={changes.outputs} />
            </LogSection>
          )}

          {!live && phase !== "loading" && isEmptyDiagnostics && (
            <LogNotice icon={CircleCheck}>No diagnostics recorded for this run.</LogNotice>
          )}

          {!live && phase !== "loading" && isEmptyAll && (
            <LogNotice icon={Layers}>No events recorded for this run.</LogNotice>
          )}

          {live && isEmptyDiagnostics && events.length > 0 && (
            <LogNotice icon={CircleCheck}>No diagnostics recorded yet.</LogNotice>
          )}
        </div>

        {live ? (
          <div className="flex items-center gap-2 border-t bg-muted/30 px-4 py-2.5 text-xs text-info">
            <span className="relative flex size-2" aria-hidden="true">
              <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-current opacity-60 motion-reduce:animate-none" />
              <span className="relative inline-flex size-2 rounded-full bg-current" />
            </span>
            <span>
              {preview ? "Preview" : "Update"} in progress ·{" "}
              <span className="text-muted-foreground">
                {state.mode === "all" && rows.length === 0
                  ? "waiting for the first engine events…"
                  : "new events appear here as the engine reports them"}
              </span>
            </span>
          </div>
        ) : (
          state.mode === "all" &&
          summary && <SummaryFooter event={summary} preview={preview} status={status} />
        )}
      </div>
    </section>
  );
}

function LogSection({
  title,
  count,
  children,
}: {
  title: string;
  count: string;
  children: ReactNode;
}) {
  return (
    <div className="border-b border-border/70 last:border-b-0">
      <div className="sticky top-0 z-10 bg-card">
        <div className="flex items-center justify-between gap-2 border-b border-border/70 bg-muted/30 px-4 py-2 text-xs font-medium text-muted-foreground">
          <h3>{title}</h3>
          <span className="font-mono tabular-nums">{count}</span>
        </div>
      </div>
      {children}
    </div>
  );
}

function LogNotice({
  icon: Icon,
  spin,
  children,
}: {
  icon: LucideIcon;
  spin?: boolean;
  children: ReactNode;
}) {
  return (
    <p className="flex items-center justify-center gap-2 px-4 py-12 text-sm text-muted-foreground">
      <Icon
        className={cn("size-4", spin && "animate-spin motion-reduce:animate-none")}
        aria-hidden="true"
      />
      {children}
    </p>
  );
}

function glyphFor(row: ResourceDisplayRow): string {
  if (row.failed) return "!";
  const marker = row.marker.trim();
  if (marker === "+-") return "±";
  if (marker === "-" || marker === "--") return "−";
  return marker;
}

function rowTone(row: ResourceDisplayRow, pending: boolean): ToneVariant {
  if (row.failed) return "destructive";
  if (pending) return "info";
  if (row.marker.trim() === "") return "muted";
  return operationTone(row.op);
}

function ResourceLogRow({
  row,
  depth,
  pending,
  preview,
  token,
  descId,
  messages,
  expanded,
  onExpandedChange,
}: {
  row: ResourceDisplayRow;
  depth: number;
  pending: boolean;
  preview: boolean;
  token: string;
  descId: string;
  messages: RunEvent[];
  expanded: boolean;
  onExpandedChange: (open: boolean) => void;
}) {
  const tone = rowTone(row, pending);
  const glyph = glyphFor(row);
  const { errors, warnings } = countSeverities(messages);
  const otherMessages = messages.length - errors - warnings;
  const duration =
    !preview && row.done && row.seconds !== undefined
      ? row.seconds < 1
        ? "<1s"
        : formatSeconds(row.seconds)
      : null;

  const body = (
    <>
      <span
        aria-hidden="true"
        className={cn(
          "mt-0.5 inline-flex size-5 shrink-0 items-center justify-center rounded-md font-mono text-[11px] font-semibold ring-1 ring-inset",
          toneGlyph[tone],
        )}
      >
        {glyph || <Layers className="size-3" />}
      </span>

      <span
        id={descId}
        className="min-w-0"
        style={depth > 0 ? { paddingInlineStart: `${Math.min(depth, 6) * 0.875}rem` } : undefined}
      >
        <span className="block truncate text-sm font-medium text-foreground" title={row.name}>
          {row.name}
        </span>
        <span className="block truncate font-mono text-xs text-muted-foreground" title={row.urn}>
          {row.type}
          {row.diffs.length > 0 && (
            <span className="text-muted-foreground/75"> · {formatDiffKeys(row.diffs)}</span>
          )}
        </span>
      </span>

      <span className="col-start-2 flex flex-wrap items-center gap-x-2.5 gap-y-1 sm:col-start-3 sm:justify-end">
        {errors > 0 && <SdkToneBadge tone="destructive">{plural(errors, "error")}</SdkToneBadge>}
        {warnings > 0 && (
          <SdkToneBadge tone="warning">{plural(warnings, "warning")}</SdkToneBadge>
        )}
        {otherMessages > 0 && (
          <SdkToneBadge tone="muted">{plural(otherMessages, "message")}</SdkToneBadge>
        )}
        <span
          className={cn(
            "inline-flex items-center gap-1 text-xs font-medium whitespace-nowrap",
            toneText[tone],
          )}
        >
          {pending && (
            <LoaderCircle
              className="size-3 animate-spin motion-reduce:animate-none"
              aria-hidden="true"
            />
          )}
          {row.status}
          {pending && "…"}
        </span>
        {duration && (
          <span className="w-9 text-right font-mono text-[11px] text-muted-foreground tabular-nums">
            {duration}
          </span>
        )}
      </span>
    </>
  );

  const layout =
    "grid grid-cols-[1.25rem_minmax(0,1fr)] items-start gap-x-3 gap-y-1.5 px-4 py-2 sm:grid-cols-[1.25rem_minmax(0,1fr)_auto] sm:items-center";

  if (messages.length === 0) {
    return <li className={cn(layout, row.failed && "bg-destructive/5")}>{body}</li>;
  }

  return (
    <li className={cn(row.failed && "bg-destructive/5")}>
      <Collapsible open={expanded} onOpenChange={onExpandedChange}>
        <CollapsibleTrigger
          aria-label={`Details for trace ${token}`}
          aria-describedby={descId}
          className={cn(
            layout,
            "relative w-full cursor-pointer text-left transition-colors hover:bg-accent/40 sm:grid-cols-[1.25rem_minmax(0,1fr)_auto_1rem] data-open:[&_[data-chevron]]:rotate-90",
            focusRing,
          )}
        >
          {body}
          <ChevronRight
            data-chevron=""
            aria-hidden="true"
            className="absolute top-3 right-3 size-3.5 text-muted-foreground transition-transform duration-150 sm:static sm:col-start-4"
          />
        </CollapsibleTrigger>
        <CollapsiblePanel>
          <div className="flex flex-col gap-2 pr-4 pb-3 pl-12">
            {messages.map((event) => (
              <LogMessage key={event.sequence} event={event} preview={preview} />
            ))}
          </div>
        </CollapsiblePanel>
      </Collapsible>
    </li>
  );
}

function DiagnosticOutput({
  events,
  rows,
  preview,
}: {
  events: RunEvent[];
  rows: ResourceDisplayRow[];
  preview: boolean;
}) {
  const stdout = events.filter((event) => event.kind === "stdout");
  const groups = new Map<string, RunEvent[]>();
  for (const event of events) {
    if (event.kind === "stdout") continue;
    const urn = diagnosticUrn(event);
    const list = groups.get(urn);
    if (list) list.push(event);
    else groups.set(urn, [event]);
  }
  const byUrn = new Map(rows.map((row) => [row.urn, row]));
  return (
    <div className="flex flex-col gap-4 px-4 py-3">
      {stdout.length > 0 && (
        <div className="rounded-lg border bg-muted/40 px-3 py-2">
          {stdout.map((event) => (
            <LogMessage key={event.sequence} event={event} preview={preview} />
          ))}
        </div>
      )}
      {[...groups.entries()].map(([urn, grouped]) => {
        const row = byUrn.get(urn);
        return (
          <div className="flex flex-col gap-2" key={urn || "stack"}>
            <h4 className="flex min-w-0 items-baseline gap-2">
              <span className="truncate text-sm font-medium text-foreground">
                {row ? row.name : "Stack"}
              </span>
              {row && (
                <span className="truncate font-mono text-xs text-muted-foreground">
                  {row.type}
                </span>
              )}
            </h4>
            {grouped.map((event) => (
              <LogMessage key={event.sequence} event={event} preview={preview} />
            ))}
          </div>
        );
      })}
    </div>
  );
}

function LogMessage({ event, preview }: { event: RunEvent; preview: boolean }) {
  const line = formatEventLine(event, preview);
  if (!line) return null;
  const text = line.text.replace(/\s+$/, "");
  if (event.kind === "stdout") {
    return (
      <pre className="font-mono text-xs leading-5 whitespace-pre-wrap break-words text-foreground/90">
        {text}
      </pre>
    );
  }
  const severity = eventSeverity(event);
  const style = severityStyles[severity];
  const Icon = style.icon;
  return (
    <div className={cn("flex items-start gap-2.5 rounded-lg border px-3 py-2", style.box)}>
      <Icon className={cn("mt-0.5 size-3.5 shrink-0", style.iconClass)} aria-hidden="true" />
      {!text.toLowerCase().startsWith(severity) && (
        <span className="sr-only">{severity}: </span>
      )}
      <pre className="min-w-0 flex-1 font-mono text-xs leading-5 whitespace-pre-wrap break-words text-foreground">
        {text}
      </pre>
    </div>
  );
}

function OutputList({ outputs }: { outputs: RunChanges["outputs"] }) {
  return (
    <dl className="grid grid-cols-[minmax(0,auto)_minmax(0,1fr)] gap-x-4 px-4 py-1 font-mono text-xs leading-5">
      {outputs.map((entry) => {
        const tone: ToneVariant | null =
          entry.kind === "add"
            ? "success"
            : entry.kind === "remove"
              ? "destructive"
              : entry.kind === "update"
                ? "warning"
                : null;
        const absent = <span className="text-muted-foreground italic">(absent)</span>;
        return (
          <div
            className="col-span-2 grid grid-cols-subgrid border-b border-border/50 py-1.5 last:border-b-0"
            key={entry.key}
          >
            <dt
              className={cn(
                "flex max-w-56 items-start gap-1.5 truncate",
                tone ? toneText[tone] : "text-muted-foreground",
              )}
              title={entry.key}
            >
              <span aria-hidden="true" className="w-2.5 shrink-0 font-semibold">
                {entry.kind === "add"
                  ? "+"
                  : entry.kind === "remove"
                    ? "−"
                    : entry.kind === "update"
                      ? "~"
                      : ""}
              </span>
              <span className="truncate">{entry.key}</span>
            </dt>
            <dd className="min-w-0 whitespace-pre-wrap break-words text-foreground">
              {entry.kind === "update" ? (
                <>
                  <span className="text-muted-foreground line-through decoration-muted-foreground/50">
                    {entry.oldPresent ? displayValue(entry.oldValue) : "(absent)"}
                  </span>
                  <span className="text-muted-foreground" aria-hidden="true">
                    {" → "}
                  </span>
                  <span className="sr-only"> changed to </span>
                  {entry.newPresent ? displayValue(entry.newValue) : absent}
                </>
              ) : entry.kind === "remove" ? (
                entry.oldPresent ? (
                  displayValue(entry.oldValue)
                ) : (
                  absent
                )
              ) : entry.newPresent ? (
                displayValue(entry.newValue)
              ) : (
                absent
              )}
            </dd>
          </div>
        );
      })}
    </dl>
  );
}

function SummaryFooter({
  event,
  preview,
  status,
}: {
  event: RunEvent;
  preview: boolean;
  status: string;
}) {
  const line = formatEventLine(event, preview);
  if (!line) return null;
  const failed = status === "failed" || status === "cancelled";
  const [headline, ...details] = line.text.split(" · ");
  const Icon = failed ? CircleX : CircleCheck;
  return (
    <div
      className={cn(
        "flex flex-wrap items-center gap-x-2 gap-y-1 border-t px-4 py-2.5 text-xs",
        failed ? "bg-destructive/6" : "bg-muted/30",
      )}
    >
      <Icon
        className={cn("size-3.5", failed ? "text-destructive" : "text-success")}
        aria-hidden="true"
      />
      <span className={cn("font-medium", failed ? "text-destructive" : "text-foreground")}>
        {failed ? headline.replace(/ complete$/, ` ${status}`) : headline}
      </span>
      {details.length > 0 && (
        <span className="text-muted-foreground tabular-nums">{details.join(" · ")}</span>
      )}
    </div>
  );
}
