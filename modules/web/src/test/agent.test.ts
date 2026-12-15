import { describe, expect, test } from "bun:test";
import type { createAgent } from "@ui-sdk/react/agent";

import { activeSnapshotEntries, findLabelCollisions, type SnapshotEntry } from "@/test/agent";

function entry(
  label: string,
  overrides: Partial<SnapshotEntry> & { items?: unknown[] } = {},
): SnapshotEntry {
  return {
    ref: label,
    component: "button",
    label,
    ...overrides,
  } as SnapshotEntry;
}

describe("agent snapshot collision helper", () => {
  test("detects punctuation-folded and word-contained label collisions", () => {
    expect(
      findLabelCollisions([entry("Edit corp"), entry("Edit: corp")]),
    ).toHaveLength(1);
    expect(
      findLabelCollisions([entry("Inspect api-prod"), entry("Inspect api_prod")]),
    ).toHaveLength(1);
    expect(
      findLabelCollisions([entry("Force unlock acme/infra/prod"), entry("Force unlock acme/infra/prod-eu")]),
    ).toHaveLength(1);
  });

  test("allows non-word substrings and independent item scopes across components", () => {
    expect(
      findLabelCollisions([
        entry("Open update v1"),
        entry("Open update v14"),
        entry("Explorer status filter", {
          component: "segmented-control",
          items: [
            { value: "all", label: "All 2" },
            { value: "running", label: "Running 0" },
            { value: "failed", label: "Failed 1" },
          ],
        }),
        entry("Recent updates filter", {
          component: "segmented-control",
          items: [
            { value: "all", label: "All" },
            { value: "running", label: "Running" },
            { value: "failed", label: "Failed" },
          ],
        }),
      ]),
    ).toEqual([]);
  });

  test("detects duplicate or word-contained items within the same component", () => {
    expect(
      findLabelCollisions([
        entry("Status filter", {
          component: "select",
          items: [
            { value: "all", label: "All" },
            { value: "all-active", label: "All active" },
          ],
        }),
      ]),
    ).toHaveLength(1);
  });

  test("flags empty or punctuation-only labels and unnamed items", () => {
    expect(findLabelCollisions([entry("---")])).toHaveLength(1);
    expect(
      findLabelCollisions([
        entry("Status filter", {
          component: "select",
          items: [
            { value: "active", label: "Active" },
            { value: "blank", label: "   " },
          ],
        }),
      ]),
    ).toHaveLength(1);
  });

  test("filters offPage, more, and closed summary entries", () => {
    const fakeAgent = {
      snapshot: () => [
        entry("Visible button"),
        entry("Stale button", { offPage: true }),
        entry("More", { component: "more" }),
        entry("", { component: "closed", ref: "closed" }),
      ],
    } as unknown as ReturnType<typeof createAgent>;

    expect(activeSnapshotEntries(fakeAgent).map((item) => item.label)).toEqual(["Visible button"]);
  });
});
