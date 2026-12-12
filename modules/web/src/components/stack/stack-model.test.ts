import { describe, expect, test } from "bun:test";

import { buildResourceTree, buildTreeData, resourceControlName, resourceIdentities } from "@/components/stack/stack-model";
import type { PulumiResource } from "@/lib/api";

const URN = "urn:pulumi:dev::app::random:index/randomId:RandomId::token";

describe("resource identities", () => {
  test("keeps pending-delete keys distinct from URNs and stable as other copies are deleted", () => {
    const live: PulumiResource = { urn: URN, id: "c" };
    const first: PulumiResource = { urn: URN, id: "a", delete: true };
    const second: PulumiResource = { urn: URN, id: "b", delete: true };
    const suffixed: PulumiResource = { urn: `${URN}#pending-delete-1` };

    const identities = resourceIdentities([live, first, second, suffixed]);
    const keys = [live, first, second, suffixed].map((resource) => identities.get(resource)!.key);
    expect(new Set(keys).size).toBe(4);
    expect(identities.get(live)!.key).toBe(URN);
    expect(resourceControlName(second, identities.get(second))).toBe("pending-delete copy 2 of token");

    const after = resourceIdentities([live, second]);
    expect(after.get(second)!.key).toBe(identities.get(second)!.key);
    expect(resourceControlName(second, after.get(second))).toBe("pending-delete copy of token");
  });

  test("separates pending-delete copies that share an id", () => {
    const copies: PulumiResource[] = [
      { urn: URN, id: "none", delete: true },
      { urn: URN, id: "none", delete: true },
    ];
    const identities = resourceIdentities(copies);
    expect(identities.get(copies[0])!.key).not.toBe(identities.get(copies[1])!.key);
  });

  test("builds a filtered tree from the matching copy only", () => {
    const stack: PulumiResource = { urn: "urn:pulumi:dev::app::pulumi:pulumi:Stack::app-dev" };
    const live: PulumiResource = { urn: URN, id: "b", parent: stack.urn };
    const old: PulumiResource = { urn: URN, id: "a", parent: stack.urn, delete: true };

    const tree = buildTreeData(buildResourceTree([live], [stack, live, old], { includeAncestors: true }));
    expect(tree.items.map((item) => item.value)).toEqual([stack.urn]);
    expect(tree.items[0].children?.map((item) => item.value)).toEqual([URN]);
  });
});
