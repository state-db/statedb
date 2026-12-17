import { availableParallelism } from "node:os";
import { statSync } from "node:fs";

// Forward explicit CLI arguments (file filters, -t, --bail, etc.) straight to `bun test`.
const cliArgs = process.argv.slice(2);
if (cliArgs.length > 0) {
  const proc = Bun.spawn(["bun", "test", ...cliArgs], {
    stdin: "inherit",
    stdout: "inherit",
    stderr: "inherit",
  });
  process.exit(await proc.exited);
}

// Match Bun's default test file conventions while skipping dependencies and build output.
const TEST_FILE_PATTERN = /[._](test|spec)\.[cm]?[jt]sx?$/;
const glob = new Bun.Glob("**/*.{ts,tsx,js,jsx,mts,cts,mjs,cjs}");
const files: { path: string; weight: number }[] = [];
for await (const path of glob.scan(".")) {
  if (
    path.startsWith("node_modules/") ||
    path.startsWith("dist/") ||
    !TEST_FILE_PATTERN.test(path)
  ) {
    continue;
  }
  const bytes = statSync(path).size;
  // UI tests render React + jsdom and dominate runtime; weight them heavier so shards balance.
  const weight = path.endsWith(".ui.test.tsx") ? bytes * 6 : bytes;
  files.push({ path, weight });
}

if (files.length === 0) {
  console.error("web tests: no test files matched");
  process.exit(1);
}

files.sort((a, b) => b.weight - a.weight || a.path.localeCompare(b.path));

const requested = Number.parseInt(process.env.WEB_TEST_WORKERS ?? "", 10);
const workers = Math.max(
  1,
  Math.min(files.length, Number.isFinite(requested) && requested > 0 ? requested : Math.min(availableParallelism(), 4)),
);

const shards: { files: string[]; load: number }[] = Array.from({ length: workers }, () => ({
  files: [],
  load: 0,
}));

for (const file of files) {
  let lightest = shards[0];
  for (let i = 1; i < shards.length; i += 1) {
    if (shards[i].load < lightest.load) lightest = shards[i];
  }
  lightest.files.push(file.path);
  lightest.load += file.weight;
}

const startedAt = performance.now();
const runs = shards
  .filter((shard) => shard.files.length > 0)
  .map(async (shard) => {
    const proc = Bun.spawn(["bun", "test", ...shard.files], {
      stdout: "pipe",
      stderr: "pipe",
    });
    const [stdout, stderr, exitCode] = await Promise.all([
      new Response(proc.stdout).text(),
      new Response(proc.stderr).text(),
      proc.exited,
    ]);
    return { shard, stdout, stderr, exitCode };
  });

const results = await Promise.all(runs);
let totalPass = 0;
let totalFail = 0;
let failed = false;

function lastSummaryCount(text: string, label: "pass" | "fail"): number {
  const plain = Bun.stripANSI(text);
  const pattern = new RegExp(`^\\s*(\\d+)\\s+${label}$`, "gm");
  let count = 0;
  for (const match of plain.matchAll(pattern)) {
    count = Number.parseInt(match[1], 10);
  }
  return count;
}

for (const result of results) {
  const combined = `${result.stdout}\n${result.stderr}`;
  totalPass += lastSummaryCount(combined, "pass");
  totalFail += lastSummaryCount(combined, "fail");
  if (result.exitCode !== 0) {
    failed = true;
    process.stderr.write(result.stdout);
    process.stderr.write(result.stderr);
  }
}

const elapsedSeconds = ((performance.now() - startedAt) / 1000).toFixed(2);
console.log(
  `web tests: ${totalPass} pass, ${totalFail} fail across ${files.length} files (${results.length} workers, ${elapsedSeconds}s)`,
);

if (failed || totalPass === 0) {
  process.exit(1);
}
