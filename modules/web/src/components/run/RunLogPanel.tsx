import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ArrowDown, ChevronDown } from "lucide-react";
import { useEffect, useId, useMemo, useRef, type MutableRefObject } from "react";

import { SdkLoadError, SdkSegmentedTabs } from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
import {
  asText,
  diagnosticClass,
  diagnosticUrn,
  formatDiffKeys,
  formatEventLine,
  formatSeconds,
  formatSequenceToken,
  isDisplayableDiagnostic,
  isDisplayableMessage,
  isRecord,
  markerClass,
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
  const visibleMessages = useMemo(
    () =>
      state.mode === "diagnostics"
        ? messages.filter(isDisplayableDiagnostic)
        : messages,
    [messages, state.mode],
  );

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

  const isEmptyAll =
    state.mode === "all" &&
    rows.length === 0 &&
    sectionMessages.length === 0 &&
    changes.outputs.length === 0 &&
    !summary;
  const isEmptyDiagnostics = state.mode === "diagnostics" && visibleMessages.length === 0;

  return (
    <section aria-label="Run log" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <SdkSegmentedTabs<LogOutputMode>
          label="Output mode"
          value={state.mode}
          onValueChange={(mode) => onStateChange((current) => ({ ...current, mode }))}
          options={[
            { value: "all", label: "All" },
            { value: "diagnostics", label: "Diagnostics only" },
          ]}
        />

        <div className="flex items-center gap-3">
          {live && (
            <span className="text-xs text-muted-foreground">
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

      <div className="overflow-hidden rounded-xl border border-shelf bg-abyss text-mist">
        <div
          ref={viewportRef}
          role="region"
          aria-label="Run log output"
          tabIndex={0}
          onScroll={handleScroll}
          className={cn("scroll-thin h-[32rem] overflow-auto", focusRing)}
        >
          <div className="flex min-w-[42rem] flex-col p-4 font-mono text-xs leading-5">
            {phase === "loading" && events.length === 0 && (
              <p className="text-haze-lit">Loading run events…</p>
            )}

            {state.mode === "all" && rows.length > 0 && (
              <div className="grid grid-cols-[2rem_minmax(12rem,1fr)_minmax(10rem,1fr)_minmax(10rem,auto)] gap-x-2">
                <div className="col-span-4 mb-3 grid grid-cols-subgrid border-b border-shelf pb-2 text-haze-lit">
                  <span />
                  <span>Type</span>
                  <span>Name</span>
                  <span>{preview ? "Plan" : "Status"}</span>
                </div>
                {rows.map((row) => {
                  const rowMessages = inlineMessages.get(row.urn) ?? [];
                  const hasErrorDiag = rowMessages.some(
                    (event) => event.severity === "error" || event.kind === "error",
                  );
                  const expanded = state.expandedRows[row.urn] ?? (row.failed || hasErrorDiag);
                  const token = formatSequenceToken("E", row.sequence, seqWidth);
                  return (
                    <ResourceLogRow
                      key={`${row.urn}-${row.op}`}
                      row={row}
                      rows={rows}
                      preview={preview}
                      token={token}
                      descId={`${baseId}-trace-${row.sequence}`}
                      messages={rowMessages}
                      expanded={expanded}
                      onExpandedChange={(open) =>
                        onStateChange((current) => ({
                          ...current,
                          expandedRows: { ...current.expandedRows, [row.urn]: open },
                        }))
                      }
                    />
                  );
                })}
              </div>
            )}

            {sectionMessages.length > 0 && (
              <section
                className={cn(
                  "flex flex-col",
                  state.mode === "all" && rows.length > 0 && "mt-5 border-t border-shelf pt-4",
                )}
              >
                {state.mode === "all" && (
                  <h3 className="mb-2 font-sans text-xs font-medium uppercase tracking-wide text-haze-lit">
                    Diagnostics and output
                  </h3>
                )}
                <DiagnosticOutput events={sectionMessages} rows={rows} preview={preview} />
              </section>
            )}

            {state.mode === "all" && <OutputsSection outputs={changes.outputs} />}

            {state.mode === "all" && summary && (
              <SummaryLogLine event={summary} preview={preview} status={status} />
            )}

            {!live && phase !== "loading" && isEmptyDiagnostics && (
              <p className="text-haze-lit">No diagnostics recorded for this run.</p>
            )}

            {!live && phase !== "loading" && isEmptyAll && (
              <p className="text-haze-lit">No events recorded for this run.</p>
            )}

            {live && isEmptyDiagnostics && events.length > 0 && (
              <p className="text-haze-lit">No diagnostics recorded yet.</p>
            )}

            {live && (
              <div
                className={cn(
                  "flex items-center gap-2 text-biolume",
                  (rows.length > 0 || visibleMessages.length > 0 || summary) &&
                    "mt-4 border-t border-shelf pt-3",
                )}
              >
                <span className="relative flex size-2" aria-hidden="true">
                  <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-current opacity-60" />
                  <span className="relative inline-flex size-2 rounded-full bg-current" />
                </span>
                <span>
                  {preview ? "Preview" : "Update"} in progress ·{" "}
                  {state.mode === "all" && rows.length === 0
                    ? "waiting for the first engine events…"
                    : "new events appear here as the engine reports them"}
                </span>
              </div>
            )}
          </div>
        </div>
      </div>
    </section>
  );
}

function ResourceLogRow({
  row,
  rows,
  preview,
  token,
  descId,
  messages,
  expanded,
  onExpandedChange,
}: {
  row: ResourceDisplayRow;
  rows: ResourceDisplayRow[];
  preview: boolean;
  token: string;
  descId: string;
  messages: RunEvent[];
  expanded: boolean;
  onExpandedChange: (open: boolean) => void;
}) {
  const depth = resourceDepth(row, rows);
  const statusContent = (
    <span className={cn(!row.done && "animate-pulse text-biolume", row.failed && "text-coral-lit")}>
      {row.status}
      {!row.done && "…"}
      {!preview && row.done && row.seconds !== undefined && (
        <span className="text-haze-lit">
          {" "}
          · {row.seconds < 1 ? "<1s" : formatSeconds(row.seconds)}
        </span>
      )}
      {row.diffs.length > 0 && (
        <span className="text-haze-lit"> · diff: {formatDiffKeys(row.diffs)}</span>
      )}
      {row.info && <span className="text-haze-lit"> · {row.info}</span>}
    </span>
  );

  if (messages.length === 0) {
    return (
      <div className="col-span-4 grid grid-cols-subgrid items-baseline py-1">
        <span className={cn("font-semibold", markerClass(row.marker))}>
          {row.failed ? "! " : row.marker}
        </span>
        <span className="truncate" title={row.type}>
          {row.type}
        </span>
        <span
          className="truncate"
          style={{ paddingLeft: `${depth * 1.25}rem` }}
          title={row.name}
        >
          {row.name}
        </span>
        {statusContent}
      </div>
    );
  }

  return (
    <Collapsible
      open={expanded}
      onOpenChange={onExpandedChange}
      className="col-span-4 grid grid-cols-subgrid"
    >
      <div id={descId} className="col-span-4 grid grid-cols-subgrid items-baseline py-1">
        <span className={cn("font-semibold", markerClass(row.marker))}>
          {row.failed ? "! " : row.marker}
        </span>
        <span className="truncate" title={row.type}>
          {row.type}
        </span>
        <span
          className="truncate"
          style={{ paddingLeft: `${depth * 1.25}rem` }}
          title={row.name}
        >
          {row.name}
        </span>
        <div className="flex items-center justify-between gap-2">
          <div className="min-w-0">{statusContent}</div>
          <CollapsibleTrigger
            aria-label={`Details for trace ${token}`}
            aria-describedby={descId}
            className={cn(
              "inline-flex size-5 shrink-0 cursor-pointer items-center justify-center rounded text-haze-lit hover:bg-shelf/60 hover:text-mist data-open:[&_svg]:rotate-180",
              focusRing,
            )}
          >
            <ChevronDown size={13} className="transition-transform" aria-hidden="true" />
          </CollapsibleTrigger>
        </div>
      </div>
      <CollapsiblePanel className="col-span-4">
        <div className="mb-1 ml-8 border-l border-shelf pl-3">
          {messages.map((event) => (
            <LogLine key={event.sequence} event={event} preview={preview} />
          ))}
        </div>
      </CollapsiblePanel>
    </Collapsible>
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
  const diagnostics = events.filter((event) => event.kind !== "stdout");
  const groups = new Map<string, RunEvent[]>();
  for (const event of diagnostics) {
    const body =
      event.kind === "diagnostic" && isRecord(event.payload.diagnosticEvent)
        ? event.payload.diagnosticEvent
        : {};
    const urn = asText(body.urn);
    const list = groups.get(urn);
    if (list) list.push(event);
    else groups.set(urn, [event]);
  }
  const names = new Map(rows.map((row) => [row.urn, `${row.type} (${row.name})`]));
  return (
    <div className="flex flex-col gap-3">
      {stdout.map((event) => (
        <LogLine key={event.sequence} event={event} preview={preview} />
      ))}
      {[...groups.entries()].map(([urn, grouped]) => (
        <section className="flex flex-col" key={urn || "stack"}>
          <h4 className="mb-1 text-haze-lit">{names.get(urn) ?? "Stack"}:</h4>
          <div className="pl-4">
            {grouped.map((event) => (
              <LogLine key={event.sequence} event={event} preview={preview} />
            ))}
          </div>
        </section>
      ))}
    </div>
  );
}

function OutputsSection({ outputs }: { outputs: RunChanges["outputs"] }) {
  if (outputs.length === 0) return null;
  return (
    <section className="mt-5 flex flex-col border-t border-shelf pt-4">
      <h3 className="mb-2 font-sans text-xs font-medium uppercase tracking-wide text-haze-lit">
        Outputs
      </h3>
      {outputs.map((entry) => {
        const marker =
          entry.kind === "add"
            ? "+ "
            : entry.kind === "remove"
              ? "- "
              : entry.kind === "update"
                ? "~ "
                : "  ";
        return (
          <div className="grid grid-cols-[1.25rem_minmax(0,1fr)] gap-2 py-0.5" key={entry.key}>
            <span
              className={cn("select-none font-semibold", markerClass(marker))}
              aria-hidden="true"
            >
              {marker}
            </span>
            <span className="whitespace-pre-wrap break-words">
              {entry.key}:{" "}
              {entry.kind === "update" ? (
                <>
                  {entry.oldPresent ? displayValue(entry.oldValue) : "(absent)"}{" "}
                  <span className="text-haze-lit">{"=>"}</span>{" "}
                  {entry.newPresent ? displayValue(entry.newValue) : "(absent)"}
                </>
              ) : entry.kind === "remove" ? (
                entry.oldPresent ? displayValue(entry.oldValue) : "(absent)"
              ) : entry.newPresent ? (
                displayValue(entry.newValue)
              ) : (
                "(absent)"
              )}
            </span>
          </div>
        );
      })}
    </section>
  );
}

function LogLine({ event, preview }: { event: RunEvent; preview: boolean }) {
  const line = formatEventLine(event, preview);
  if (!line) return null;
  return (
    <div
      className={cn(
        "grid grid-cols-[1.25rem_minmax(0,1fr)] gap-2 py-0.5",
        diagnosticClass(event),
      )}
    >
      <span
        className={cn("select-none font-semibold", markerClass(line.marker))}
        aria-hidden="true"
      >
        {line.marker}
      </span>
      <span className="whitespace-pre-wrap break-words">{line.text}</span>
    </div>
  );
}

function SummaryLogLine({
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
  return (
    <div className="mt-5 border-t border-shelf pt-4">
      <div
        className={cn(
          "grid grid-cols-[1.25rem_minmax(0,1fr)] gap-2 py-0.5",
          failed && "text-coral-lit",
        )}
      >
        <span
          className={cn(
            "select-none font-semibold",
            failed ? "text-coral-lit" : markerClass(line.marker),
          )}
          aria-hidden="true"
        >
          {failed ? "! " : line.marker}
        </span>
        <span className="whitespace-pre-wrap break-words">
          {line.text}
          {failed ? ` (${status})` : ""}
        </span>
      </div>
    </div>
  );
}
