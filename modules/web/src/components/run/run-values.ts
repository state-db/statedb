import { isPulumiSecret } from "@/lib/pulumi-secrets";

export const SECRET = Symbol("secret");

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function asText(value: unknown, fallback = ""): string {
  return typeof value === "string"
    ? value
    : typeof value === "number" || typeof value === "boolean"
      ? String(value)
      : fallback;
}

export function isSecretConfig(value: unknown): boolean {
  if (value === SECRET) return true;
  if (isPulumiSecret(value)) return true;
  return isRecord(value) && value.secret === true;
}

export function hasSecretValue(value: unknown): boolean {
  if (isSecretConfig(value)) return true;
  if (Array.isArray(value)) return value.some(hasSecretValue);
  if (isRecord(value)) return Object.values(value).some(hasSecretValue);
  return false;
}

export function sanitizeNestedSecrets(value: unknown): unknown {
  if (isSecretConfig(value)) return "[secret]";
  if (Array.isArray(value)) return value.map(sanitizeNestedSecrets);
  if (isRecord(value)) {
    return Object.fromEntries(
      Object.entries(value).map(([key, child]) => [key, sanitizeNestedSecrets(child)]),
    );
  }
  return value;
}

export function sanitizeTopLevelValue(value: unknown): unknown {
  if (isSecretConfig(value)) return SECRET;
  return sanitizeNestedSecrets(value);
}

function unwrapConfigValue(value: unknown): unknown {
  if (!isRecord(value)) return value;
  if ("string" in value) {
    const raw = asText(value.string);
    if (value.object === true) {
      try {
        return JSON.parse(raw) as unknown;
      } catch {
        return raw;
      }
    }
    return raw;
  }
  return "value" in value ? value.value : value;
}

export function maskConfig(config: Record<string, unknown>): Record<string, unknown> {
  return Object.fromEntries(
    Object.entries(config).map(([key, entry]) => [
      key,
      isSecretConfig(entry) ? SECRET : sanitizeNestedSecrets(unwrapConfigValue(entry)),
    ]),
  );
}

export function displayValue(value: unknown): string {
  if (isSecretConfig(value)) return "[secret]";
  if (value === undefined) return "(absent)";
  if (value === null) return "null";
  if (typeof value === "string") return value;
  return JSON.stringify(sanitizeNestedSecrets(value), null, 2);
}

export function serializeSanitizedJson(value: unknown): string {
  return JSON.stringify(sanitizeNestedSecrets(value), null, 2);
}
