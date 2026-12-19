import { describe, expect, test } from "bun:test";
import {
  compareVersions,
  ghcrTagDigest,
  indexAnnotationArgs,
  parseOptions,
  ReleaseError,
  rollChangelog,
  setChartVersion,
  UsageError,
  versionedCloudFormationPutArgs,
} from "./release";

describe("release inputs", () => {
  test("parses the public CLI", () => {
    expect(parseOptions([])).toEqual({ mode: "release", version: undefined });
    expect(parseOptions(["--version", "1.2.3", "--dry-run"])).toEqual({ mode: "dry-run", version: "1.2.3" });
    expect(parseOptions(["--rehearse"])).toEqual({ mode: "rehearse", version: undefined });
  });
  test("rejects ambiguous or incomplete arguments", () => {
    expect(() => parseOptions(["--version", "--dry-run"])).toThrow(UsageError);
    expect(() => parseOptions(["--dry-run", "--rehearse"])).toThrow(UsageError);
    expect(() => parseOptions(["--wat"])).toThrow(UsageError);
  });
});
describe("release policy", () => {
  test("compares numeric SemVer without accepting loose forms", () => {
    expect(compareVersions("1.10.0", "1.9.9")).toBe(1);
    expect(compareVersions("1.2.3", "1.2.3")).toBe(0);
    expect(() => compareVersions("01.2.3", "1.2.3")).toThrow(ReleaseError);
  });
  test("rolls only the real Unreleased heading", () => {
    const changelog = "Mention `## Unreleased` here.\n\n## Unreleased\n\n### Added\n\n- One thing\n";
    expect(rollChangelog(changelog, "0.2.0", "2026-08-22")).toBe(
      "Mention `## Unreleased` here.\n\n## Unreleased\n\n## 0.2.0 — 2026-08-22\n\n### Added\n\n- One thing\n",
    );
  });
  test("sets the chart version and the appVersion its image tag defaults to", () => {
    const chart = 'name: statedb\nversion: 0.1.0\nappVersion: "0.1.0"\nhome: x\n';
    expect(setChartVersion(chart, "0.2.0")).toBe('name: statedb\nversion: 0.2.0\nappVersion: "0.2.0"\nhome: x\n');
    expect(() => setChartVersion("name: statedb\n", "0.2.0")).toThrow(ReleaseError);
    expect(() => setChartVersion(chart, "0.2")).toThrow(ReleaseError);
  });
  test("annotates the release index so the registry can describe and link it", () => {
    const args = indexAnnotationArgs("1.2.3", "0123456789abcdef0123456789abcdef01234567");
    expect(args.filter((arg) => arg === "--annotation")).toHaveLength(args.length / 2);
    expect(args).toContain("index:org.opencontainers.image.source=https://github.com/state-db/statedb");
    expect(args).toContain("index:org.opencontainers.image.licenses=AGPL-3.0-only");
    expect(args).toContain("index:org.opencontainers.image.version=1.2.3");
    expect(args).toContain(
      "index:org.opencontainers.image.revision=0123456789abcdef0123456789abcdef01234567",
    );
    expect(() => indexAnnotationArgs("1.2", "0123456")).toThrow(ReleaseError);
  });
  test("publishes a versioned CloudFormation object only when absent", () => {
    expect(versionedCloudFormationPutArgs("installer-bucket", "1.2.3", "/tmp/template.yaml")).toEqual([
      "s3api",
      "put-object",
      "--bucket",
      "installer-bucket",
      "--key",
      "releases/1.2.3/cloudformation.yaml",
      "--body",
      "/tmp/template.yaml",
      "--content-type",
      "application/yaml",
      "--if-none-match",
      "*",
    ]);
  });
  test("resolves GHCR release tag digests via HTTP status and fails closed on errors", async () => {
    const digest = `sha256:${"a".repeat(64)}`;
    const stubFetch = (manifestResponse: Response, tokenResponse?: Response) => {
      const requests: Array<{ url: string; init?: RequestInit }> = [];
      const fetchImpl = async (url: string, init?: RequestInit) => {
        requests.push({ url, init });
        if (url.startsWith("https://ghcr.io/token?")) {
          return tokenResponse ?? Response.json({ token: "pull-token" });
        }
        return manifestResponse;
      };
      return { requests, fetchImpl };
    };

    const hit = stubFetch(new Response(null, { status: 200, headers: { "docker-content-digest": digest } }));
    expect(await ghcrTagDigest("ghcr.io/state-db/statedb", "1.2.3", hit.fetchImpl)).toBe(digest);
    expect(hit.requests[0].url).toBe(
      "https://ghcr.io/token?service=ghcr.io&scope=repository%3Astate-db%2Fstatedb%3Apull",
    );
    expect(hit.requests[1].url).toBe("https://ghcr.io/v2/state-db/statedb/manifests/1.2.3");
    expect(hit.requests[1].init?.method).toBe("HEAD");

    const absent = stubFetch(new Response(null, { status: 404 }));
    expect(await ghcrTagDigest("ghcr.io/state-db/statedb", "1.2.3", absent.fetchImpl)).toBeUndefined();

    for (const status of [401, 403, 429, 500, 503]) {
      const failed = stubFetch(new Response(null, { status }));
      await expect(ghcrTagDigest("ghcr.io/state-db/statedb", "1.2.3", failed.fetchImpl)).rejects.toThrow(
        ReleaseError,
      );
    }

    const badToken = stubFetch(new Response(null, { status: 404 }), new Response(null, { status: 502 }));
    await expect(ghcrTagDigest("ghcr.io/state-db/statedb", "1.2.3", badToken.fetchImpl)).rejects.toThrow(
      ReleaseError,
    );

    const missingDigest = stubFetch(new Response(null, { status: 200 }));
    await expect(
      ghcrTagDigest("ghcr.io/state-db/statedb", "1.2.3", missingDigest.fetchImpl),
    ).rejects.toThrow(ReleaseError);

    await expect(ghcrTagDigest("docker.io/state-db/statedb", "1.2.3", hit.fetchImpl)).rejects.toThrow(
      ReleaseError,
    );
  });
});
