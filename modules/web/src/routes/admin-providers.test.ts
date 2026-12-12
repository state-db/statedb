import { describe, expect, test } from "bun:test";

import { isHttpUrl, parseScopes, providerErrors, providerWrite } from "@/routes/admin-providers";

describe("OIDC provider form", () => {
  test("normalizes comma-separated scopes", () => {
    expect(parseScopes("openid, profile, email, profile, ")).toEqual([
      "openid",
      "profile",
      "email",
    ]);
  });

  test("accepts only absolute HTTP(S) issuer URLs", () => {
    expect(isHttpUrl("https://id.example.com/tenant")).toBe(true);
    expect(isHttpUrl("http://localhost:8080/realms/test")).toBe(true);
    expect(isHttpUrl("id.example.com")).toBe(false);
    expect(isHttpUrl("javascript:alert(1)")).toBe(false);
  });

  test("creates providers disabled without changing enabled during edits", () => {
    const values = {
      name: " company-sso ",
      issuerUrl: " https://id.example.com/ ",
      clientId: " console ",
      clientSecret: "secret",
      scopes: "openid, email",
    };

    expect(providerWrite(values, false).enabled).toBe(false);
    expect(providerWrite(values, true)).not.toHaveProperty("enabled");
  });

  test("validates every field and requires a secret only when creating", () => {
    const empty = { name: "", issuerUrl: "", clientId: "", clientSecret: "", scopes: "" };
    expect(Object.keys(providerErrors(empty, false)).sort()).toEqual(
      ["clientId", "clientSecret", "issuerUrl", "name", "scopes"],
    );
    expect(providerErrors(empty, true)).not.toHaveProperty("clientSecret");

    const invalid = { name: "Company SSO", issuerUrl: "id.example.com", clientId: "console", clientSecret: "s", scopes: "profile" };
    expect(providerErrors(invalid, false)).toEqual({
      name: "Use 1–63 lowercase letters, numbers, or hyphens.",
      issuerUrl: "Enter an absolute HTTP(S) URL.",
      scopes: "Scopes must include openid.",
    });

    const valid = { name: "company-sso", issuerUrl: "https://id.example.com", clientId: "console", clientSecret: "s", scopes: "openid" };
    expect(providerErrors(valid, false)).toEqual({});
  });
});
