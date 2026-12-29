import { describe, expect, test } from "bun:test";

import { cliEndpoints } from "@/lib/cli-endpoints";

const browser = { origin: "http://localhost:8080", host: "localhost:8080" };

describe("cliEndpoints", () => {
  test("uses the browser address when no public URL is configured", () => {
    expect(cliEndpoints(null, browser)).toEqual({
      pulumiUrl: "http://localhost:8080/pulumi",
      host: "localhost:8080",
    });
  });

  test("uses the configured public URL", () => {
    expect(cliEndpoints("https://statedb.example.com/", browser)).toEqual({
      pulumiUrl: "https://statedb.example.com/pulumi",
      host: "statedb.example.com",
    });
  });

  test("keeps a configured path prefix for Pulumi", () => {
    expect(cliEndpoints("https://infra.example.com/statedb", browser)).toEqual({
      pulumiUrl: "https://infra.example.com/statedb/pulumi",
      host: "infra.example.com",
    });
  });
});
