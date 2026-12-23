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
