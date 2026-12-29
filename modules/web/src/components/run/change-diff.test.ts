import { describe, expect, test } from "bun:test";

import { classifyOutputChange, classifyPropertyChange } from "@/components/run/change-diff";
import type { RunOutputChange, RunPropertyChange } from "@/lib/api";

function property(overrides: Partial<RunPropertyChange>): RunPropertyChange {
  return {
    path: "name",
    kind: "update",
    internal: false,
    secret: false,
    oldPresent: true,
    oldValue: "old",
    newPresent: true,
    newValue: "new",
    ...overrides,
  };
}

function output(overrides: Partial<RunOutputChange>): RunOutputChange {
  return {
    key: "endpoint",
    kind: "update",
    oldPresent: true,
    oldValue: "old",
    newPresent: true,
    newValue: "new",
    ...overrides,
  };
}

const absent = { oldPresent: false, oldValue: null, newPresent: false, newValue: null };

describe("classifyPropertyChange", () => {
  test.each([
    { op: "update", kind: "update", action: "changed" },
    { op: "update", kind: "unknown", action: "changed" },
    { op: "update", kind: "add", action: "added" },
    { op: "update", kind: "delete", action: "removed" },
    { op: "create", kind: "unknown", action: "added" },
    { op: "delete", kind: "unknown", action: "removed" },
  ])("records no value for a $kind property on $op", ({ op, kind, action }) => {
    const view = classifyPropertyChange(property({ ...absent, kind, secret: true }), {
      op,
      showInternal: false,
    });
    expect<unknown>(view).toEqual({ kind: "unrecorded", action, forcesReplacement: false });
  });

  test("keeps the replacement cause of an unrecorded value", () => {
    const view = classifyPropertyChange(property({ ...absent, kind: "update-replace" }), {
      op: "replace",
      showInternal: false,
    });
    expect(view).toEqual({ kind: "unrecorded", action: "changed", forcesReplacement: true });
  });
});

describe("classifyOutputChange", () => {
  test("records no value when neither side is present", () => {
    expect(classifyOutputChange(output(absent))).toEqual({
      kind: "unrecorded",
      action: "changed",
      forcesReplacement: false,
    });
  });

  test.each([
    { name: "a secret", value: "[secret]" },
    { name: "a nested secret", value: { user: "admin", password: "[secret]" } },
    { name: "a secret in an array", value: [{ token: "[secret]" }] },
  ])("shows an update to $name as a secret change", ({ value }) => {
    const view = classifyOutputChange(
      output({ oldValue: value, newValue: structuredClone(value) }),
    );
    expect(view).toEqual({ kind: "secret", action: "changed", forcesReplacement: false });
  });

  test("does not report an unchanged secret as changed", () => {
    const view = classifyOutputChange(
      output({ kind: "same", oldValue: "[secret]", newValue: "[secret]" }),
    );
    expect(view.kind).not.toBe("secret");
  });

  test("keeps equal values without a secret as they are", () => {
    expect(classifyOutputChange(output({ oldValue: 1, newValue: 1 }))).toMatchObject({
      kind: "inline",
      action: "update",
      oldText: "1",
      newText: "1",
    });
  });

  test("diffs the visible part of an output that also holds a secret", () => {
    const view = classifyOutputChange(
      output({
        oldValue: { host: "a.example", password: "[secret]" },
        newValue: { host: "b.example", password: "[secret]" },
      }),
    );
    expect(view.kind).toBe("lines");
  });

  test("shows changed scalars inline", () => {
    expect(classifyOutputChange(output({}))).toEqual({
      kind: "inline",
      action: "update",
      oldText: '"old"',
      newText: '"new"',
      forcesReplacement: false,
    });
  });

  test("shows an added or removed scalar on one side", () => {
    expect(
      classifyOutputChange(output({ kind: "add", oldPresent: false, oldValue: null })),
    ).toMatchObject({ kind: "inline", action: "add", newText: '"new"' });
    expect(
      classifyOutputChange(output({ kind: "remove", newPresent: false, newValue: null })),
    ).toMatchObject({ kind: "inline", action: "remove", oldText: '"old"' });
  });

  test("diffs multiline text by line", () => {
    const view = classifyOutputChange(output({ oldValue: "a\nb", newValue: "a\nc" }));
    expect(view).toMatchObject({
      kind: "lines",
      lines: [
        { sign: " ", text: "a" },
        { sign: "-", text: "b" },
        { sign: "+", text: "c" },
      ],
    });
  });

  test("names a JSON change that only reformats", () => {
    const view = classifyOutputChange(
      output({ oldValue: '{"a":1,"b":2}', newValue: '{ "b": 2, "a": 1 }' }),
    );
    expect(view).toMatchObject({ kind: "formatting", hint: "JSON document" });
  });

  test("shows a created property as a plain value", () => {
    const view = classifyPropertyChange(
      property({ kind: "add", oldPresent: false, oldValue: null }),
      { op: "create", showInternal: false },
    );
    expect(view).toMatchObject({ kind: "plain", mode: "create", text: '"new"' });
  });
});
