import { describe, expect, test } from "bun:test";

import { buildResourceTree, buildTreeData, indexResourcesByUrn, resourceIdentities } from "@/components/stack/stack-model";
import type { PulumiResource } from "@/lib/api";

const URN = "urn:pulumi:dev::app::random:index/randomId:RandomId::token";

describe("resource identities", () => {
  test("gives every copy of a repeated URN its own key and name", () => {
    const first: PulumiResource = { urn: URN, delete: true };
    const live: PulumiResource = { urn: URN };
    const second: PulumiResource = { urn: URN, delete: true };

    const identities = resourceIdentities([first, live, second]);
    expect([first, live, second].map((resource) => identities.get(resource)!.key))
      .toEqual([URN, JSON.stringify([URN, 1]), JSON.stringify([URN, 2])]);
    expect([first, live, second].map((resource) => identities.get(resource)!.name))
      .toEqual(["pending-delete copy 1 of token", "token", "pending-delete copy 2 of token"]);
    expect(indexResourcesByUrn([first, live, second]).get(URN)).toBe(live);
  });

  test("names a single pending-delete copy without a number", () => {
    const live: PulumiResource = { urn: URN };
    const old: PulumiResource = { urn: URN, delete: true };
    expect(resourceIdentities([live, old]).get(old)!.name).toBe("pending-delete copy of token");
  });

  test("builds a filtered tree from the matching copy only", () => {
    const stack: PulumiResource = { urn: "urn:pulumi:dev::app::pulumi:pulumi:Stack::app-dev" };
    const live: PulumiResource = { urn: URN, parent: stack.urn };
    const old: PulumiResource = { urn: URN, parent: stack.urn, delete: true };

    const tree = buildTreeData(buildResourceTree([old], [stack, live, old], { includeAncestors: true }));
    expect(tree.items.map((item) => item.value)).toEqual([stack.urn]);
    expect(tree.items[0].children?.map((item) => item.value)).toEqual([JSON.stringify([URN, 1])]);
  });
});
