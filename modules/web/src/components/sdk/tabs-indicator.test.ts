import { expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { join } from "node:path";

const css = readFileSync(join(import.meta.dir, "../../index.css"), "utf8");

test("places the tab underline under the selected tab, not under the last tab row", () => {
  const rule = css.match(/\[data-slot="tabs-indicator"\] \{[^}]*\}/)?.[0] ?? "";
  expect(rule).toContain("--active-tab-top");
  expect(rule).toContain("--active-tab-height");
  expect(rule).not.toContain("bottom:");
});
