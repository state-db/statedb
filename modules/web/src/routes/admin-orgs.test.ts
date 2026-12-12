import { describe, expect, test } from "bun:test";

import { orgNameError } from "@/routes/admin-orgs";

describe("organization names", () => {
  test("accept the URL-safe grammar", () => {
    for (const name of ["acme", "Acme.Corp", "team_1", "a-b", "x".repeat(100)]) {
      expect(orgNameError(name)).toBeUndefined();
    }
  });

  test("reject empty, malformed, long, and reserved names", () => {
    expect(orgNameError("")).toBe("Enter a name.");
    expect(orgNameError("has space")).toContain("letters, numbers");
    expect(orgNameError("x".repeat(101))).toContain("letters, numbers");
    expect(orgNameError("Console")).toBe("Console is reserved.");
  });
});
