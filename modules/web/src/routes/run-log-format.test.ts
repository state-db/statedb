import { describe, expect, test } from "bun:test";

import { PULUMI_SECRET_SIG, PULUMI_SIG_KEY } from "@/components/console/SecretBadge";
import {
  cliValue,
  opPrefix,
  shortDiff,
  stepStatus,
  summaryBlock,
  treeOrder,
} from "@/components/run/run-log-format";
import type { ResourceDisplayRow } from "@/components/run/run-model";
import type { RunPropertyChange } from "@/lib/api";

function row(overrides: Partial<ResourceDisplayRow>): ResourceDisplayRow {
  return {
    sequence: 1,
    urn: "urn",
    parent: "",
    op: "create",
    type: "t",
    name: "n",
    marker: "+ ",
    status: "created",
    info: "",
    done: true,
    failed: false,
    diffs: [],
    detail: {},
    ...overrides,
  };
}

function prop(path: string, kind: string, internal = false): RunPropertyChange {
  return {
    path,
    kind,
    internal,
    secret: false,
    oldPresent: true,
    oldValue: 1,
    newPresent: true,
    newValue: 2,
  };
}

describe("run log CLI formatting", () => {
  test("uses the CLI operation prefixes", () => {
    expect(opPrefix("create")).toBe("+ ");
    expect(opPrefix("replace")).toBe("+-");
    expect(opPrefix("delete-replaced")).toBe("--");
    expect(opPrefix("same")).toBe("  ");
  });

  test("draws tree guides with children under their parent", () => {
    const stack = row({ sequence: 1, urn: "s", type: "pulumi:pulumi:Stack" });
    const component = row({ sequence: 2, urn: "c", parent: "s" });
    const child = row({ sequence: 3, urn: "x", parent: "c" });
    const sibling = row({ sequence: 4, urn: "y", parent: "s" });
    expect(treeOrder([stack, component, sibling, child]).map((e) => [e.row.urn, e.prefix])).toEqual([
      ["s", ""],
      ["c", "├─ "],
      ["x", "│  └─ "],
      ["y", "└─ "],
    ]);
  });

  test("summarizes property diffs by top-level key for updates only", () => {
    const properties = [
      prop("labels[0].value", "update"),
      prop("labels[1]", "add"),
      prop("tags.env", "delete"),
      prop("__defaults", "add", true),
    ];
    expect(shortDiff("update", properties)).toBe("diff: +labels-tags~labels");
    expect(shortDiff("create", properties)).toBe("");
  });

  test("formats status like the CLI", () => {
    const opts = { live: false, preview: false, root: false };
    expect(stepStatus(row({ seconds: 3 }), opts)).toBe("created (3s)");
    expect(stepStatus(row({ seconds: 0 }), opts)).toBe("created (<1s)");
    expect(stepStatus(row({ failed: true, status: "creating failed" }), opts)).toBe(
      "**creating failed**",
    );
    expect(stepStatus(row({ done: false, status: "creating" }), opts)).toBe(
      "creating (interrupted)",
    );
    expect(stepStatus(row({ op: "same", marker: "  ", status: "unchanged" }), opts)).toBe("");
  });

  test("renders values with quoted strings, aligned keys, and masked secrets", () => {
    expect(cliValue("x")).toBe('"x"');
    expect(cliValue(null)).toBe("<null>");
    expect(cliValue({ api: "a", worker: "b" }, 4)).toBe(
      '{\n        api   : "a"\n        worker: "b"\n    }',
    );
    const secret = { [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG, ciphertext: "v1:never-render" };
    expect(cliValue({ token: secret })).not.toContain("never-render");
    expect(cliValue(secret)).toBe("[secret]");
    expect(cliValue("[secret]")).toBe("[secret]");
  });

  test("prints the Resources block and Duration", () => {
    expect(
      summaryBlock({ replace: 1, same: 5 }, { preview: false, durationSeconds: 1, errored: 1 }),
    ).toEqual({
      lines: [
        { prefix: "+-", text: "1 replaced", op: "replace" },
        { prefix: "", text: "5 unchanged" },
        { prefix: "", text: "1 errored", tone: "error" },
      ],
      duration: "1s",
    });
    const preview = summaryBlock(
      { create: 2, update: 1, same: 3 },
      { preview: true, errored: 0 },
    );
    expect(preview.lines.map((line) => `${line.prefix}${line.text}`)).toEqual([
      "+ 2 to create",
      "~ 1 to update",
      "3 changes. 3 unchanged",
    ]);
    expect(preview.duration).toBeNull();
    expect(summaryBlock({}, { preview: false, durationSeconds: 75, errored: 0 }).duration).toBe(
      "1m15s",
    );
  });
});
