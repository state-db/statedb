import { describe, expect, test } from "bun:test";

import { changeTotal, changeTotals, summarizeChanges } from "@/lib/change-counts";

describe("changeTotals", () => {
  test("counts a replacement once however Pulumi reports it", () => {
    const replaced = { create: 0, update: 0, delete: 0, replace: 2, same: 3 };
    expect(changeTotals({ replace: 2, same: 3 })).toEqual(replaced);
    expect(
      changeTotals({ replace: 2, "create-replacement": 2, "delete-replaced": 2, same: 3 }),
    ).toEqual(replaced);
    expect(changeTotals({ "create-replacement": 2, "delete-replaced": 2, same: 3 })).toEqual(
      replaced,
    );
  });

  test("keeps creates, updates and deletes separate from replacements", () => {
    expect(
      changeTotals({ create: 1, update: 2, delete: 3, "create-replacement": 4, "delete-replaced": 4 }),
    ).toEqual({ create: 1, update: 2, delete: 3, replace: 4, same: 0 });
  });

  test("takes the largest substep and falls back when replace is an explicit zero", () => {
    expect(changeTotals({ replace: 0, "create-replacement": 2, "delete-replaced": 1 }).replace).toBe(2);
    expect(changeTotals({ "discard-replaced": 3 }).replace).toBe(3);
    expect(changeTotals({ replace: 0 }).replace).toBe(0);
  });
});

describe("summarizeChanges", () => {
  test("keeps creates and deletes apart from the steps of a replacement", () => {
    expect(
      summarizeChanges({
        resourceChanges: {
          create: 1,
          "create-replacement": 1,
          "delete-replaced": 1,
          delete: 2,
          update: 3,
          move: 4,
          same: 5,
        },
      }),
    ).toEqual({ created: 1, updated: 3, deleted: 2, replaced: 1, moved: 4, unchanged: 5, outputs: 0, imported: 0, forgotten: 0 });
  });

  test("counts outputs the plan changes", () => {
    const counts = summarizeChanges({ resourceChanges: { same: 3 }, outputChanges: 1 });
    expect(counts?.outputs).toBe(1);
    expect(changeTotal(counts!)).toBe(1);
  });

  test("counts an import or a discard as one change, and a replacement's own substeps once", () => {
    const counts = summarizeChanges({
      resourceChanges: {
        import: 2,
        discard: 1,
        "import-replacement": 1,
        "create-replacement": 1,
        "delete-replaced": 1,
        "discard-replaced": 1,
      },
    });
    expect(counts?.imported).toBe(2);
    expect(counts?.forgotten).toBe(1);
    expect(counts?.replaced).toBe(1);
    expect(changeTotal(counts!)).toBe(4);
    expect(summarizeChanges({ resourceChanges: { import: 1 } })?.created).toBe(0);
  });

  test("has nothing to summarize without a summary", () => {
    expect(summarizeChanges(null)).toBeNull();
    expect(summarizeChanges({})).toBeNull();
  });

  test("totals what changed, not what stayed", () => {
    expect(
      changeTotal({ created: 1, updated: 1, deleted: 1, replaced: 1, moved: 1, unchanged: 9, outputs: 1, imported: 1, forgotten: 1 }),
    ).toBe(8);
  });
});
