import type { RunChangeSummary } from "@/lib/api";

// A type alias, not an interface, so Object.entries over it yields numbers.
export type ChangeTotals = {
  create: number;
  update: number;
  delete: number;
  replace: number;
  same: number;
};

const REPLACEMENT_SUBSTEPS = ["create-replacement", "delete-replaced", "discard-replaced"];

/**
 * Per-resource totals from a summary's `resourceChanges`. Pulumi emits several steps for one
 * replacement but counts only the logical `replace`; when a summary lists substeps instead, each
 * names the same resources, so the largest is the replacement count.
 */
export function changeTotals(changes: Record<string, unknown>): ChangeTotals {
  const count = (op: string) => Number(changes[op] ?? 0) || 0;
  return {
    create: count("create"),
    update: count("update"),
    delete: count("delete"),
    replace: count("replace") || Math.max(0, ...REPLACEMENT_SUBSTEPS.map(count)),
    same: count("same"),
  };
}

export interface ChangeSummary {
  created: number;
  updated: number;
  deleted: number;
  replaced: number;
  moved: number;
  unchanged: number;
  /** Outputs a Terraform plan changes; the engine counts these apart from resources. */
  outputs: number;
  imported: number;
  /** Resources dropped from state without being deleted. */
  forgotten: number;
}

export function summarizeChanges(summary: RunChangeSummary | null | undefined): ChangeSummary | null {
  const changes = summary?.resourceChanges;
  const outputs = Number(summary?.outputChanges ?? 0) || 0;
  if (!changes && outputs === 0) return null;
  const count = (op: string) => Number(changes?.[op] ?? 0) || 0;
  const totals = changeTotals(changes ?? {});
  return {
    created: totals.create,
    updated: totals.update,
    deleted: totals.delete,
    replaced: totals.replace,
    moved: count("move"),
    unchanged: totals.same,
    outputs,
    // Only the plain steps: a replacement's import-replacement and discard-replaced are its own.
    imported: count("import"),
    forgotten: count("discard"),
  };
}

/** What a run changes: everything but the resources it leaves alone. */
export function changeTotal(counts: ChangeSummary): number {
  return counts.created + counts.updated + counts.deleted + counts.replaced + counts.moved + counts.outputs + counts.imported + counts.forgotten;
}
