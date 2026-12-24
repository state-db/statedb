/**
 * Refresh homepage test counts and source links after changing the CLI suites.
 *
 *   ./dev -- bash -lc 'cd site && bun run generate:test-wall'
 */
import { readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const out = join(repoRoot, "site/src/data/test-wall.json");

const contractTest = "modules/app/src/test/java/app/statedb/app/contract/ContractReplayTest.java";
const smokeDir = "modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke";
const faultDir = `${smokeDir}/faults`;

const read = (path) => readFileSync(join(repoRoot, path), "utf8");

const javaFiles = (dir, suffix) =>
  readdirSync(join(repoRoot, dir))
    .filter((f) => f.endsWith(`${suffix}.java`))
    .map((f) => `${dir}/${f}`);

const smokeFiles = javaFiles(smokeDir, "SmokeIT");
const faultFiles = javaFiles(faultDir, "FaultIT");

const countTests = (files) =>
  files.reduce((sum, path) => sum + (read(path).match(/^\s*@(Parameterized)?Test\b/gm) ?? []).length, 0);

const counts = {
  recordings: new Set(read(contractTest).match(/"\d{2}[a-z]?-[a-z0-9-]+"/g)).size,
  smoke: countTests(smokeFiles),
  faults: countTests(faultFiles),
};

for (const [name, count] of Object.entries(counts)) {
  if (!count) throw new Error(`test wall: found no ${name}`);
}

const cli = [
  { label: "Pulumi replay", path: contractTest },
  { label: "Stack lifecycle", path: `${smokeDir}/StackLifecycleSmokeIT.java` },
  { label: "Stack references", path: `${smokeDir}/StackReferenceSmokeIT.java` },
  { label: "Preview tokens", path: `${smokeDir}/PreviewTokenSmokeIT.java` },
  { label: "State edits", path: `${smokeDir}/StateEditSmokeIT.java` },
  { label: "Terraform & OpenTofu", path: `${smokeDir}/TerraformCliSmokeIT.java` },
];

const faults = [
  { label: "Crash recovery", path: `${faultDir}/CrashRecoveryFaultIT.java` },
  { label: "Stack contention", path: `${faultDir}/ConcurrentUpdateFaultIT.java` },
  { label: "Lease renewal", path: `${faultDir}/LeaseRenewalFaultIT.java` },
  { label: "Forced cancel", path: `${faultDir}/ForcedCancelFaultIT.java` },
  { label: "Provider failure", path: `${faultDir}/FailedDeploymentFaultIT.java` },
  { label: "Secret durability", path: `${faultDir}/SecretsDurabilityFaultIT.java` },
  { label: "Invalid import", path: `${faultDir}/CorruptedImportFaultIT.java` },
];

const sources = new Set([contractTest, ...smokeFiles, ...faultFiles]);
for (const { path } of [...cli, ...faults]) {
  if (!sources.has(path)) throw new Error(`test wall: missing source ${path}`);
}
for (const file of faultFiles) {
  if (!faults.some(({ path }) => path === file)) throw new Error(`test wall: missing label for ${file}`);
}

writeFileSync(out, `${JSON.stringify({ counts, cli, faults }, null, 2)}\n`);
console.log(relative(repoRoot, out), counts);
