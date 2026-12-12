import { describe, expect, test } from "bun:test";

import { nextSort, sortRows, type SdkColumn } from "@/components/sdk/controls";

type Row = { name: string; used: string | null };

const columns: SdkColumn<Row>[] = [
  { id: "name", header: "Name", cell: (row) => row.name, sortValue: (row) => row.name },
  { id: "used", header: "Used", cell: (row) => row.used, sortValue: (row) => row.used },
];

const rows: Row[] = [
  { name: "b", used: null },
  { name: "a", used: "2026-01-02" },
  { name: "c", used: "2026-01-01" },
];

describe("data table sorting", () => {
  test("cycles ascending, descending, then unsorted", () => {
    const first = nextSort(null, "name");
    expect(first).toEqual({ column: "name", direction: "ascending" });
    const second = nextSort(first, "name");
    expect(second).toEqual({ column: "name", direction: "descending" });
    expect(nextSort(second, "name")).toBeNull();
    expect(nextSort(second, "used")).toEqual({ column: "used", direction: "ascending" });
  });

  test("sorts by the column value and keeps empty values last", () => {
    const names = (sorted: Row[]) => sorted.map((row) => row.name);
    expect(names(sortRows(rows, columns, null))).toEqual(["b", "a", "c"]);
    expect(names(sortRows(rows, columns, { column: "name", direction: "descending" }))).toEqual(["c", "b", "a"]);
    expect(names(sortRows(rows, columns, { column: "used", direction: "ascending" }))).toEqual(["c", "a", "b"]);
    expect(names(sortRows(rows, columns, { column: "used", direction: "descending" }))).toEqual(["a", "c", "b"]);
  });
});
