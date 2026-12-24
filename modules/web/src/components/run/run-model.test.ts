import { describe, expect, test } from "bun:test";

import { movedFromName } from "@/components/run/run-model";

describe("movedFromName", () => {
  test("keeps a `::` inside the address a Terraform resource moved from", () => {
    const movedFrom = 'urn:tofu:prod::aws:aws_instance::aws_instance.node["2001:db8::1"]';
    expect(movedFromName({ movedFrom })).toBe('aws_instance.node["2001:db8::1"]');
  });

  test("names the old name of a Pulumi resource", () => {
    const movedFrom = "urn:pulumi:prod::platform::aws:s3/bucket:Bucket::assets";
    expect(movedFromName({ movedFrom })).toBe("assets");
  });

  test("names nothing for a resource that did not move", () => {
    expect(movedFromName({ movedFrom: null })).toBeNull();
    expect(movedFromName({})).toBeNull();
  });
});
