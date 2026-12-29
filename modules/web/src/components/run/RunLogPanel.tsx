import { Button } from "@ui-sdk/react/button";
import { Collapsible, CollapsiblePanel, CollapsibleTrigger } from "@ui-sdk/react/collapsible";
import { ArrowDown, ChevronRight } from "lucide-react";
import {
  useEffect,
  useId,
  useMemo,
  useRef,
  type MutableRefObject,
  type ReactNode,
} from "react";

import {
  cliValue,
  infoCounts,
  OP_TONE_CLASS,
  opName,
  opPrefix,
  opTone,
  shortDiff,
  stepStatus,
  summaryBlock,
  treeOrder,
} from "@/components/run/run-log-format";
import {
  asText,
  diagnosticUrn,
  formatEventLine,
  formatSequenceToken,
  isDisplayableDiagnostic,
  isDisplayableMessage,
  isRecord,
  resourceRows,
  sequenceTokenWidth,
  type ResourceDisplayRow,
  type RunEventFeedState,
} from "@/components/run/run-model";
import { resourceName, resourceType } from "@/components/stack/stack-model";
import { SdkLoadError, SdkSegmentedTabs } from "@/components/sdk/controls";
import { focusRing, sdkButtonClass } from "@/components/sdk/styles";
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

function eventSeverity(event: RunEvent): Severity {
  if (event.kind === "error" || event.severity === "error") return "error";
  if (event.severity === "warning") return "warning";
  return "info";
}

const severityClass: Record<Severity, string> = {
  error: "text-coral-lit",
  warning: "text-gold-lit",
  info: "text-mist",
};

interface MessageCounts {
  errors: number;
  warnings: number;
  messages: number;
  last?: RunEvent;
}

export function RunLogPanel({
  eventFeed,
  changes,
  live,
  preview,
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
  const tree = useMemo(() => treeOrder(rows), [rows]);
  const seqWidth = useMemo(
    () => sequenceTokenWidth(rows.map((row) => row.sequence)),
    [rows],
  );
  const propertiesByUrn = useMemo(
    () =>
      new Map(
        [...changes.changed, ...changes.unchanged, ...changes.activity].map((change) => [
          change.urn,
          change.properties,
        ]),
      ),
    [changes],
  );
  const rootRow = useMemo(
    () => rows.find((row) => row.type === "pulumi:pulumi:Stack"),
    [rows],
  );

  const messages = useMemo(() => events.filter(isDisplayableMessage), [events]);
  const visibleMessages = useMemo(
    () =>
      state.mode === "diagnostics" ? messages.filter(isDisplayableDiagnostic) : messages,
    [messages, state.mode],
  );

  // Grouped by resource in display order like the CLI's Diagnostics section;
  // stack-level messages and program output belong to the stack.
  const diagnosticGroups = useMemo(() => {
    const groups = new Map<string, RunEvent[]>();
    for (const event of visibleMessages) {
      const urn = diagnosticUrn(event);
      const key = urn || rootRow?.urn || "";
      const list = groups.get(key);
      if (list) list.push(event);
      else groups.set(key, [event]);
    }
    const order = new Map(tree.map((entry, index) => [entry.row.urn, index]));
    return [...groups.entries()].sort(
      ([a], [b]) => (order.get(a) ?? -1) - (order.get(b) ?? -1),
    );
  }, [rootRow, tree, visibleMessages]);

  const rowMessageCounts = useMemo(() => {
    const counts = new Map<string, MessageCounts>();
    for (const event of messages) {
      if (event.kind === "stdout") continue;
      const urn = diagnosticUrn(event) || rootRow?.urn || "";
      const entry = counts.get(urn) ?? { errors: 0, warnings: 0, messages: 0 };
      const severity = eventSeverity(event);
      if (severity === "error") entry.errors += 1;
      else if (severity === "warning") entry.warnings += 1;
      else entry.messages += 1;
      entry.last = event;
      counts.set(urn, entry);
    }
    return counts;
  }, [messages, rootRow]);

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

  const all = state.mode === "all";
  const isEmptyAll =
    all &&
    rows.length === 0 &&
    visibleMessages.length === 0 &&
    changes.outputs.length === 0 &&
    !summary;
  const isEmptyDiagnostics = !all && visibleMessages.length === 0;
  const failedCount = rows.filter((row) => row.failed).length;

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
          className={cn("scroll-thin max-h-[min(40rem,72vh)] overflow-auto", focusRing)}
        >
          <div className="w-max min-w-full p-4 font-mono text-xs leading-5 whitespace-pre">
            {phase === "loading" && events.length === 0 && (
              <p className="text-haze-lit">Loading run events…</p>
            )}

            {all && tree.length > 0 && (
              <div className="grid grid-cols-[1rem_2ch_max-content_max-content_max-content_minmax(0,1fr)] gap-x-[2ch]">
                <div className="col-span-6 grid grid-cols-subgrid font-semibold">
                  <span />
                  <span />
                  <span>Type</span>
                  <span>Name</span>
                  <span>{preview ? "Plan" : "Status"}</span>
                  <span>Info</span>
                </div>
                {tree.map(({ row, prefix }) => {
                  const counts = rowMessageCounts.get(row.urn);
                  const info: string[] = [];
                  const diff = shortDiff(row.op, propertiesByUrn.get(row.urn) ?? []);
                  if (diff) info.push(`[${diff}]`);
                  if (live) {
                    const last = counts?.last ? formatEventLine(counts.last, preview) : null;
                    if (last) info.push(last.text.split("\n")[0] ?? "");
                  } else if (counts) {
                    info.push(...infoCounts(counts.errors, counts.warnings, counts.messages));
                  }
                  return (
                    <TraceRow
                      key={row.urn}
                      row={row}
                      treePrefix={prefix}
                      status={stepStatus(row, { live, preview, root: row === rootRow })}
                      info={info.join("; ")}
                      infoTone={
                        counts?.errors ? "error" : counts?.warnings ? "warning" : undefined
                      }
                      token={formatSequenceToken("E", row.sequence, seqWidth)}
                      descId={`${baseId}-trace-${row.sequence}`}
                      expanded={state.expandedRows[row.urn] ?? row.failed}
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

            {diagnosticGroups.length > 0 && (
              <LogBlock title="Diagnostics:">
                {diagnosticGroups.map(([urn, grouped]) => {
                  const row = rows.find((candidate) => candidate.urn === urn);
                  return (
                    <div key={urn || "stack"} className="mb-4 last:mb-0">
                      <div className="text-(--tide-lit)">
                        {"  "}
                        {row
                          ? `${row.type} (${row.name}):`
                          : urn
                            ? urnHeader(urn)
                            : "pulumi:pulumi:Stack:"}
                      </div>
                      {grouped.map((event) => (
                        <MessageLines key={event.sequence} event={event} preview={preview} />
                      ))}
                    </div>
                  );
                })}
              </LogBlock>
            )}

            {all && changes.outputs.length > 0 && (
              <LogBlock title="Outputs:">
                <OutputLines outputs={changes.outputs} />
              </LogBlock>
            )}

            {all && summary && (
              <SummaryLines event={summary} preview={preview} errored={failedCount} />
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
              <div className="mt-5 flex items-center gap-2 text-biolume">
                <span className="relative flex size-2" aria-hidden="true">
                  <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-current opacity-60 motion-reduce:animate-none" />
                  <span className="relative inline-flex size-2 rounded-full bg-current" />
                </span>
                <span>
                  {preview ? "Previewing update" : "Updating"}{" "}
                  <span className="text-haze-lit">
                    {all && rows.length === 0
                      ? "· waiting for the first engine events…"
                      : "· new events appear here as the engine reports them"}
                  </span>
                </span>
              </div>
            )}
          </div>
        </div>
      </div>
    </section>
  );
}

function urnHeader(urn: string): string {
  if (!urn.includes("::")) return `${urn}:`;
  // A child's URN type is "parentType$type"; step rows show only the last one.
  const type = resourceType({ urn }).split("$").pop();
  return `${type} (${resourceName({ urn })}):`;
}

function LogBlock({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="mt-5 first:mt-0">
      <div className="font-semibold">{title}</div>
      {children}
    </div>
  );
}

function TraceRow({
  row,
  treePrefix,
  status,
  info,
  infoTone,
  token,
  descId,
  expanded,
  onExpandedChange,
}: {
  row: ResourceDisplayRow;
  treePrefix: string;
  status: string;
  info: string;
  infoTone?: "error" | "warning";
  token: string;
  descId: string;
  expanded: boolean;
  onExpandedChange: (open: boolean) => void;
}) {
  const tone = OP_TONE_CLASS[opTone(row.op)];
  const interrupted = status.endsWith("(interrupted)");
  return (
    <Collapsible
      open={expanded}
      onOpenChange={onExpandedChange}
      className="col-span-6 grid grid-cols-subgrid"
    >
      <CollapsibleTrigger
        aria-label={`Details for trace ${token}`}
        aria-describedby={descId}
        className={cn(
          "col-span-6 grid cursor-pointer grid-cols-subgrid rounded-sm text-left hover:bg-shelf/50 data-open:[&_[data-chevron]]:rotate-90",
          focusRing,
        )}
      >
        <ChevronRight
          data-chevron=""
          aria-hidden="true"
          className="mt-[3px] size-3.5 text-haze-lit transition-transform duration-150"
        />
        <span className={cn("font-semibold", tone)}>{opPrefix(row.op)}</span>
        <span id={descId}>
          <span className="text-haze-lit">{treePrefix}</span>
          {row.type}
        </span>
        <span>{row.name}</span>
        <span
          className={cn(
            row.failed ? "text-coral-lit" : interrupted ? "text-gold-lit" : tone,
            !row.done && !interrupted && status && "animate-pulse",
          )}
        >
          {status}
        </span>
        <span
          className={cn(
            infoTone === "error"
              ? "text-coral-lit"
              : infoTone === "warning"
                ? "text-gold-lit"
                : "text-haze-lit",
          )}
        >
          {info}
        </span>
      </CollapsibleTrigger>
      <CollapsiblePanel className="col-span-5 col-start-2">
        <TraceDetail row={row} />
      </CollapsiblePanel>
    </Collapsible>
  );
}

// The CLI's per-resource change header: operation, type, and identifying metadata.
function TraceDetail({ row }: { row: ResourceDisplayRow }) {
  const metadata =
    isRecord(row.detail) && isRecord(row.detail.metadata) ? row.detail.metadata : {};
  const state = isRecord(metadata.new) ? metadata.new : isRecord(metadata.old) ? metadata.old : {};
  const id = asText(state.id);
  const provider = asText(metadata.provider) || asText(state.provider);
  return (
    <div className="pb-1 text-haze-lit">
      <div className={OP_TONE_CLASS[opTone(row.op)]}>
        {`${opPrefix(row.op)}${row.type}: (${opName(row.op)})`}
      </div>
      {id && <div>{`    [id=${id}]`}</div>}
      <div>{`    [urn=${row.urn}]`}</div>
      {provider && <div>{`    [provider=${provider}]`}</div>}
    </div>
  );
}

function MessageLines({ event, preview }: { event: RunEvent; preview: boolean }) {
  const line = formatEventLine(event, preview);
  if (!line) return null;
  const text = line.text.replace(/\s+$/, "");
  if (!text) return null;
  const indented = text
    .split("\n")
    .map((part) => `    ${part}`)
    .join("\n");
  return <div className={severityClass[eventSeverity(event)]}>{indented}</div>;
}

const outputMarker: Record<RunChanges["outputs"][number]["kind"], string> = {
  add: "+ ",
  remove: "- ",
  update: "~ ",
  same: "  ",
};

const outputTone: Record<RunChanges["outputs"][number]["kind"], string | undefined> = {
  add: "text-kelp-lit",
  remove: "text-coral-lit",
  update: "text-gold-lit",
  same: undefined,
};

function OutputLines({ outputs }: { outputs: RunChanges["outputs"] }) {
  const width = Math.max(...outputs.map((entry) => entry.key.length));
  return (
    <>
      {outputs.map((entry) => {
        const value =
          entry.kind === "update"
            ? `${entry.oldPresent ? cliValue(entry.oldValue, 4) : "<null>"} => ${
                entry.newPresent ? cliValue(entry.newValue, 4) : "<null>"
              }`
            : entry.kind === "remove"
              ? cliValue(entry.oldValue, 4)
              : cliValue(entry.newValue, 4);
        const tone = outputTone[entry.kind];
        return (
          <div key={entry.key}>
            {"  "}
            <span className={cn("font-semibold", tone)}>{outputMarker[entry.kind]}</span>
            <span className={tone}>{entry.key.padEnd(width)}</span>: {value}
          </div>
        );
      })}
    </>
  );
}

function SummaryLines({
  event,
  preview,
  errored,
}: {
  event: RunEvent;
  preview: boolean;
  errored: number;
}) {
  const body = isRecord(event.payload.summaryEvent) ? event.payload.summaryEvent : {};
  const resourceChanges = isRecord(body.resourceChanges) ? body.resourceChanges : {};
  const durationSeconds =
    typeof body.durationSeconds === "number" ? body.durationSeconds : undefined;
  const { lines, duration } = summaryBlock(resourceChanges, {
    preview,
    durationSeconds,
    errored,
  });
  return (
    <>
      <LogBlock title="Resources:">
        {lines.map((line) => (
          <div key={line.text} className={cn(line.tone === "error" && "text-coral-lit")}>
            {"    "}
            {line.op ? (
              <span className={OP_TONE_CLASS[opTone(line.op)]}>
                {line.prefix}
                {line.text}
              </span>
            ) : (
              line.text
            )}
          </div>
        ))}
      </LogBlock>
      {duration && (
        <div className="mt-5">
          <span className="font-semibold">Duration:</span> {duration}
        </div>
      )}
    </>
  );
}
