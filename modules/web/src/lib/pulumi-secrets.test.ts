import { describe, expect, test } from "bun:test";

import {
  isPulumiSecret,
  PULUMI_ARCHIVE_SIG,
  PULUMI_ASSET_SIG,
  PULUMI_BYTE_STRING_SIG,
  PULUMI_OUTPUT_VALUE_SIG,
  PULUMI_RESOURCE_REFERENCE_SIG,
  PULUMI_SECRET_SIG,
  PULUMI_SIG_KEY,
} from "@/lib/pulumi-secrets";

describe("isPulumiSecret", () => {
  test("accepts encrypted config shapes", () => {
    expect(isPulumiSecret({ secure: "v1:abc" })).toBe(true);
    expect(isPulumiSecret({ ciphertext: "v1:abc" })).toBe(true);
  });

  test("ignores plain properties with non-string secure or ciphertext keys", () => {
    expect(isPulumiSecret({ name: "sid", secure: true, httpOnly: true })).toBe(false);
    expect(isPulumiSecret({ ciphertext: 123 })).toBe(false);
  });

  test("accepts signed secrets and unknown signatures", () => {
    expect(isPulumiSecret({ [PULUMI_SIG_KEY]: PULUMI_SECRET_SIG })).toBe(true);
    expect(isPulumiSecret({ [PULUMI_SIG_KEY]: PULUMI_OUTPUT_VALUE_SIG, secret: true })).toBe(true);
    expect(isPulumiSecret({ [PULUMI_SIG_KEY]: "unknown" })).toBe(true);
  });

  test("ignores assets, archives, resource references and byte strings", () => {
    for (const signature of [
      PULUMI_ASSET_SIG,
      PULUMI_ARCHIVE_SIG,
      PULUMI_RESOURCE_REFERENCE_SIG,
      PULUMI_BYTE_STRING_SIG,
    ]) {
      expect(isPulumiSecret({ [PULUMI_SIG_KEY]: signature })).toBe(false);
    }
  });
});
