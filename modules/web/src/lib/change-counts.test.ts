import { describe, expect, test } from "bun:test";

import { changeTotals } from "@/lib/change-counts";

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
