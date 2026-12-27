import { describe, expect, test } from "bun:test";

import { summarizeStacks } from "@/components/console/StacksTable";
import type { Workspace } from "@/lib/api";

const workspace = (resourceCount: number | null) =>
  ({ org: "acme", project: "default", stack: "net", resourceCount, drift: null, lastUpdate: null, lock: null }) as unknown as Workspace;

describe("summarizeStacks", () => {
  test("totals the known counts and flags a total that leaves out unreadable state", () => {
    const summary = summarizeStacks([workspace(3), workspace(null), workspace(4)]);

    expect(summary.resources).toBe(7);
    expect(summary.resourcesUncounted).toBe(true);
  });

  test("flags nothing when every count is known", () => {
    expect(summarizeStacks([workspace(3), workspace(0)]).resourcesUncounted).toBe(false);
  });
});
