import { describe, expect, test } from "bun:test";

import {
  classifyPropertyChange,
  countPropertyInternalDiffs,
  stripInternalKeys,
} from "@/components/run/change-diff";
import { changesEmptyState } from "@/components/run/run-model";
import {
  changeSummary,
  formatEventLine,
  formatRunDuration,
  jsonDiffLines,
  maskConfig,
  resourceRows,
  stripAnsi,
} from "@/routes/run-detail";
import type { RunChanges } from "@/lib/api";

const emptyChanges: RunChanges = { changed: [], unchanged: [], activity: [], outputs: [] };

describe("run detail presentation", () => {
  test("strips terminal and Pulumi color sequences without changing whitespace", () => {
    expect(stripAnsi("\u001b[31merror\u001b[0m\n  detail")).toBe("error\n  detail");
    expect(stripAnsi('<{%fg 3%}>warning: <{%reset%}>property "number" is deprecated'))
      .toBe('warning: property "number" is deprecated');
  });

  test("masks secret config and unwraps ordinary config values", () => {
    const masked = maskConfig({
      "db:password": { object: false, string: "do-not-render", secret: true },
      "app:region": { object: false, string: "ca-central-1", secret: false },
      "app:ports": { object: true, string: "[80,443]", secret: false },
    });
    expect(String(masked["db:password"])).not.toContain("do-not-render");
    expect(masked["app:region"]).toBe("ca-central-1");
    expect(masked["app:ports"]).toEqual([80, 443]);
  });

  test("turns structural engine events into useful log lines", () => {
    expect(formatEventLine({
      sequence: 4,
      kind: "resourcePre",
      severity: null,
      payload: {
        resourcePreEvent: {
          metadata: {
            op: "create",
            urn: "urn:pulumi:prod::networking::aws:s3/bucket:Bucket::assets",
            type: "aws:s3/bucket:Bucket",
          },
        },
      },
    }, false)).toEqual({ marker: "+ ", text: "aws:s3/bucket:Bucket assets creating" });

    expect(formatEventLine({
      sequence: 9,
      kind: "summary",
      severity: null,
      payload: {
        summaryEvent: {
          durationSeconds: 7,
          resourceChanges: { create: 1, same: 6 },
        },
      },
    }, false)).toEqual({ marker: "✓ ", text: "Update complete · 1 created · 6 unchanged · 7s" });
  });

  test("names an import and a forget in the log's summary line", () => {
    const summary = (resourceChanges: Record<string, number>) => ({
      sequence: 9,
      kind: "summary",
      severity: null,
      payload: { summaryEvent: { resourceChanges } },
    });
    const changes = { import: 1, discard: 2, same: 3 };
    expect(formatEventLine(summary(changes), false)?.text).toBe(
      "Update complete · 3 unchanged · 1 imported · 2 forgotten",
    );
    expect(formatEventLine(summary(changes), true)?.text).toBe(
      "Preview complete · 3 unchanged · 1 to import · 2 to forget",
    );
  });

  test("folds resource lifecycle events for the log", () => {
    const metadata = {
      op: "update",
      urn: "urn:pulumi:prod::app::aws:lambda/function:Function::worker",
      type: "aws:lambda/function:Function",
      new: { parent: "urn:pulumi:prod::app::pulumi:pulumi:Stack::app-prod" },
      diffs: ["environment", "timeout"],
    };
    const rows = resourceRows([
      { sequence: 1, kind: "resourcePre", severity: null, payload: { timestamp: 1000, resourcePreEvent: { metadata } } },
      { sequence: 2, kind: "resOutputs", severity: null, payload: { timestamp: 1006, resOutputsEvent: { metadata } } },
      { sequence: 3, kind: "resourcePre", severity: null, payload: { resourcePreEvent: { metadata: { ...metadata, op: "same", urn: `${metadata.urn}-same` } } } },
    ], false, {
      ...emptyChanges,
      changed: [{
        sequence: 1,
        urn: metadata.urn,
        type: metadata.type,
        name: "worker",
        op: "update",
        stateful: false,
        replaceReasons: [],
        properties: [
          { path: "environment", kind: "update", internal: false, secret: false, oldPresent: false, oldValue: null, newPresent: false, newValue: null },
          { path: "timeout", kind: "update", internal: false, secret: false, oldPresent: false, oldValue: null, newPresent: false, newValue: null },
        ],
      }],
    });
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({
      marker: "~ ",
      name: "worker",
      status: "updated",
      done: true,
      seconds: 6,
      diffs: ["environment", "timeout"],
    });
  });

  test("takes replacement operations from the canonical backend model", () => {
    const urn = "urn:pulumi:prod::app::aws:s3/bucket:Bucket::assets";
    const rows = resourceRows([
      {
        sequence: 1,
        kind: "resourcePre",
        severity: null,
        payload: {
          resourcePreEvent: {
            metadata: { op: "create-replacement", urn, type: "aws:s3/bucket:Bucket" },
          },
        },
      },
    ], false, {
      ...emptyChanges,
      changed: [{
        sequence: 1,
        urn,
        type: "aws:s3/bucket:Bucket",
        name: "assets",
        op: "replace",
        stateful: false,
        replaceReasons: [],
        properties: [],
      }],
    });

    expect(rows[0]?.op).toBe("replace");
    expect(rows[0]?.marker).toBe("+-");
  });

  test("formats live and historical durations", () => {
    expect(formatRunDuration("2026-07-19T10:00:00Z", "2026-07-19T10:02:14Z")).toBe("2m 14s");
    expect(formatRunDuration("2026-07-19T10:00:00Z", null, Date.parse("2026-07-19T10:00:09Z"))).toBe("9s");
  });

  test("counts replacements without folding them into create or delete", () => {
    const direct = { summary: { resourceChanges: { replace: 2, same: 3 } } } as never;
    expect(changeSummary(direct)).toEqual({ created: 0, updated: 0, deleted: 0, replaced: 2, moved: 0, unchanged: 3, outputs: 0, imported: 0, forgotten: 0 });

    const decomposed = {
      summary: {
        resourceChanges: {
          "create-replacement": 1,
          "delete-replaced": 1,
          create: 1,
        },
      },
    } as never;
    expect(changeSummary(decomposed)).toMatchObject({ created: 1, replaced: 1 });
  });

  test("counts a move apart from unchanged resources", () => {
    const moved = { summary: { resourceChanges: { move: 1 } } } as never;
    expect(changeSummary(moved)).toEqual({
      created: 0,
      updated: 0,
      deleted: 0,
      replaced: 0,
      moved: 1,
      unchanged: 0,
      outputs: 0,
      imported: 0,
      forgotten: 0,
    });
  });

  test("preserves non-secret sibling diffs inside partially secret containers while redacting secret wrappers", () => {
    const lines = jsonDiffLines([
      {
        path: "keepers",
        kind: "update",
        internal: false,
        secret: true,
        oldPresent: true,
        oldValue: {
          policy: '{"Effect":"Deny"}',
          credentials: { secure: "v1:never-show-old" },
        },
        newPresent: true,
        newValue: {
          policy: '{"Effect":"Allow"}',
          credentials: { secure: "v1:never-show-new" },
        },
      },
    ]);
    const text = lines.map((line) => line.text).join("\n");
    expect(text).toContain("policy: (json) {");
    expect(text).toContain('Effect: "Deny" → "Allow"');
    expect(text).not.toContain("never-show-old");
    expect(text).not.toContain("never-show-new");
  });

  test("classifies replacement causes only on replace ops, strips nested internal keys, and formats string-to-JSON swaps", () => {
    const replaceProp = {
      path: "labels[0].value",
      kind: "update-replace",
      internal: false,
      secret: false,
      oldPresent: true,
      oldValue: "prod",
      newPresent: true,
      newValue: "staging",
    };

    expect(
      classifyPropertyChange(replaceProp, { op: "replace", showInternal: false }),
    ).toMatchObject({
      kind: "inline",
      action: "update",
      oldText: '"prod"',
      newText: '"staging"',
      forcesReplacement: true,
    });

    expect(
      classifyPropertyChange(replaceProp, { op: "update", showInternal: false }),
    ).toMatchObject({
      kind: "inline",
      forcesReplacement: false,
    });

    const nestedInternal = {
      path: "labels[1]",
      kind: "update",
      internal: false,
      secret: false,
      oldPresent: true,
      oldValue: { label: "policy", value: '{"Effect":"Allow"}' },
      newPresent: true,
      newValue: { label: "hotfix", value: "manual-override", __defaults: [] },
    };
    expect(stripInternalKeys(nestedInternal.newValue)).toEqual({
      value: { label: "hotfix", value: "manual-override" },
      dropped: 1,
    });
    expect(countPropertyInternalDiffs(nestedInternal)).toBe(1);

    const hiddenView = classifyPropertyChange(nestedInternal, {
      op: "update",
      showInternal: false,
    });
    expect(hiddenView.kind).toBe("lines");
    if (hiddenView.kind === "lines") {
      expect(hiddenView.lines.map((l) => l.text).join("\n")).not.toContain("__defaults");
    }

    const shownView = classifyPropertyChange(nestedInternal, {
      op: "update",
      showInternal: true,
    });
    expect(shownView.kind).toBe("lines");
    if (shownView.kind === "lines") {
      expect(shownView.lines.map((l) => l.text).join("\n")).toContain("__defaults");
    }

    const swapView = classifyPropertyChange(
      {
        path: "labels[2].value",
        kind: "update",
        internal: false,
        secret: false,
        oldPresent: true,
        oldValue: "core",
        newPresent: true,
        newValue: '{"Version":"2012-10-17"}',
      },
      { op: "update", showInternal: false },
    );
    expect(swapView.kind).toBe("lines");
    if (swapView.kind === "lines") {
      expect(swapView.hint).toBe("text → JSON");
      expect(swapView.lines[0]).toMatchObject({ sign: "-", text: '"core"' });
      expect(swapView.lines.some((l) => l.sign === "+" && l.text.includes('"Version"'))).toBe(true);
    }

    const formattingView = classifyPropertyChange(
      {
        path: "policy",
        kind: "update",
        internal: false,
        secret: false,
        oldPresent: true,
        oldValue: '{"a":1,"b":2}',
        newPresent: true,
        newValue: '{\n  "b": 2,\n  "a": 1\n}',
      },
      { op: "update", showInternal: false },
    );
    expect(formattingView).toMatchObject({ kind: "formatting", hint: "JSON document" });
  });
});

describe("changes empty state", () => {
  const unchanged = (count: number): RunChanges => ({
    ...emptyChanges,
    unchanged: Array.from({ length: count }, (_, index) => ({
      sequence: index + 1,
      urn: `urn:pulumi:prod::app::aws:s3/bucket:Bucket::assets-${index}`,
      type: "aws:s3/bucket:Bucket",
      name: `assets-${index}`,
      op: "same",
      stateful: false,
      replaceReasons: [],
      properties: [],
    })),
  });
  const succeeded = {
    live: false,
    status: "succeeded",
    truncated: false,
    changedOutputsCount: 0,
  };

  test("reports no drift for a clean Terraform or OpenTofu check without resource rows", () => {
    for (const driftTool of ["Terraform", "OpenTofu"]) {
      expect(
        changesEmptyState({ ...succeeded, refresh: true, groups: emptyChanges, driftTool }),
      ).toEqual({
        title: "No drift detected",
        description: `${driftTool} found no state changes.`,
      });
    }
  });

  test("counts the resources a clean Pulumi drift check covered", () => {
    expect(changesEmptyState({ ...succeeded, refresh: true, groups: unchanged(3) })).toEqual({
      title: "No drift detected",
      description: "Pulumi checked 3 resources and found no state changes.",
    });
  });

  test("agrees the verb with the number of checked resources", () => {
    const describeRun = (count: number) =>
      changesEmptyState({ ...succeeded, refresh: false, groups: unchanged(count) }).description;
    expect(describeRun(1)).toBe("1 resource was checked without a displayable state change.");
    expect(describeRun(2)).toBe("2 resources were checked without a displayable state change.");
  });
});
