#!/usr/bin/env bash
# Hermetic tests for pulumi-cloud-to-statedb against fake-pulumi (no network, no Pulumi Cloud).
# The real-CLI round trip lives in the pulumi-cli-smoke module (CloudMigrationSmokeIT).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
script=$here/../pulumi-cloud-to-statedb
tools=$(mktemp -d)
# The credential-free verification VM has Go but no jq; build gojq there with the pinned toolchain.
if JQ=$(command -v jq); then
  :
elif command -v go >/dev/null; then
  GOBIN=$tools GOFLAGS=-mod=mod go install github.com/itchyny/gojq/cmd/gojq@v0.12.17
  JQ=$tools/gojq
  ln -s "$JQ" "$tools/jq"
  PATH=$tools:$PATH
else
  echo "migrate.test.sh: jq (or go, to build gojq) is required" >&2
  exit 1
fi

readonly CLOUD=https://api.pulumi.com
readonly SDB=http://statedb.test/pulumi
tag_of() { printf '%s' "$1" | tr -c 'A-Za-z0-9' '_'; }
CLOUD_TAG=$(tag_of "$CLOUD")
SDB_TAG=$(tag_of "$SDB")

T=
failures=0
cleanup() { [ -z "$T" ] || rm -rf "$T"; }
trap 'cleanup; rm -rf "$tools"' EXIT

check() {
  local what=$1
  shift
  if "$@"; then
    printf '  ok   %s\n' "$what"
  else
    printf '  FAIL %s\n' "$what"
    failures=$((failures + 1))
  fi
}

enc() { printf 'enc:%s:%s' "$1" "$(printf '%s' "$2" | base64 | tr -d '\n')"; }

cloud_stack() {
  local project=$1 stack=$2 secret=$3 extra=${4:-}
  local f=$T/fake/backends/$CLOUD_TAG/stacks/acme-cloud/$project/$stack.json
  mkdir -p "$(dirname "$f")"
  jq -n --arg p "$project" --arg s "$stack" --arg secret "$secret" --arg u "$CLOUD" '{
    version: 3,
    deployment: {
      manifest: {time: "2025-12-01T00:00:00Z"},
      secrets_providers: {type: "service", state: {url: $u, owner: "acme-cloud", project: $p, stack: $s}},
      resources: [
        {urn: "urn:pulumi:\($s)::\($p)::pulumi:pulumi:Stack::\($p)-\($s)", type: "pulumi:pulumi:Stack"},
        {urn: "urn:pulumi:\($s)::\($p)::random:index/randomPassword:RandomPassword::pw",
         outputs: {result: {"4dabf18193072939515e22adb298388d": "1b47061264138c4ac30d75fd1eb44270",
                            plaintext: ($secret | tojson)}}}
      ]}}' >"$f"
  if [ "$extra" = ciphertext ]; then
    jq '.deployment.resources[1].outputs.other = {"4dabf18193072939515e22adb298388d": "1b47061264138c4ac30d75fd1eb44270", ciphertext: "AAAA"}' \
      "$f" >"$f.tmp" && mv "$f.tmp" "$f"
  fi
  if [ "$extra" = undecrypted ]; then
    jq '.deployment.resources[1].outputs.result.plaintext = "null"' "$f" >"$f.tmp" && mv "$f.tmp" "$f"
  fi
}

# A fresh world: Cloud org acme-cloud and statedb org acme, both logged in from the caller's
# normal homes, and a repository with two projects (one nested).
setup() {
  cleanup
  T=$(mktemp -d)
  mkdir -p "$T/bin" "$T/home/.pulumi" "$T/home/.pulumi-statedb" "$T/tmp" \
    "$T/fake/backends/$CLOUD_TAG/tokens" "$T/fake/backends/$SDB_TAG/tokens" \
    "$T/repo/web" "$T/repo/services/db"
  cp "$here/fake-pulumi" "$T/bin/pulumi"
  ln -s "$JQ" "$T/bin/jq"
  chmod +x "$T/bin/pulumi"
  echo "alice acme-cloud" >"$T/fake/backends/$CLOUD_TAG/tokens/cloud-tok"
  echo "acme-cloud" >"$T/fake/backends/$CLOUD_TAG/default-org"
  echo "alice acme" >"$T/fake/backends/$SDB_TAG/tokens/sdb-tok"
  echo "acme" >"$T/fake/backends/$SDB_TAG/default-org"
  jq -n --arg u "$CLOUD" '{current: $u, accessTokens: {($u): "cloud-tok"}}' >"$T/home/.pulumi/credentials.json"
  jq -n --arg u "$SDB" '{current: $u, accessTokens: {($u): "sdb-tok"}}' >"$T/home/.pulumi-statedb/credentials.json"

  printf 'name: web\nruntime: yaml\n' >"$T/repo/web/Pulumi.yaml"
  printf 'name: "db"\r\nruntime: yaml\r\n' >"$T/repo/services/db/Pulumi.yaml"
  mkdir -p "$T/repo/node_modules/ignored" && printf 'name: ignored\n' >"$T/repo/node_modules/ignored/Pulumi.yaml"
  {
    printf 'config:\n'
    printf '  web:region: us-east-1\n'
    printf '  web:apiKey: {secure: %s}\n' "$(enc "$CLOUD_TAG" "-starts-with-dash")"
    printf '  web:cert: {secure: %s}\n' "$(enc "$CLOUD_TAG" $'line one\nline two\n')"
  } >"$T/repo/web/Pulumi.dev.yaml"
  printf 'config:\n  web:apiKey: {secure: %s}\n' "$(enc "$CLOUD_TAG" prod-key)" >"$T/repo/web/Pulumi.prod.yaml"
  cloud_stack web dev "pw-web-dev"
  cloud_stack web prod "pw-web-prod"
  cloud_stack db dev "pw-db-dev"
  local source=$T/fake/backends/$CLOUD_TAG/stacks/acme-cloud
  echo '{"vcs:kind":"gitlab.com","vcs:owner":"team","vcs:repo":"infra","vcs:root":"services/db","other":"skip"}' >"$source/db/dev.json.tags"
  echo '{"gitHub:owner":"team","gitHub:repo":"app"}' >"$source/web/dev.json.tags"
  : >"$T/fake/calls.log"
}

# run [args...]: run the script from the repository with a caller environment that would leak
# into child calls if the quarantine failed.
run() {
  set +e
  (
    cd "$T/repo"
    env -i PATH="$T/bin:/usr/bin:/bin:/usr/local/bin" HOME="$T/home" TMPDIR="$T/tmp" \
      FAKE_ROOT="$T/fake" PULUMI_BACKEND_URL=https://leaked.example/pulumi-x \
      PULUMI_ACCESS_TOKEN=leaked-tok ${EXTRA_ENV[@]+"${EXTRA_ENV[@]}"} \
      bash "$script" "$@"
  ) >"$T/out.txt" 2>&1 </dev/null
  status=$?
  set -e
  EXTRA_ENV=()
}
EXTRA_ENV=()

ledger_has() { grep -q "$(printf '\t%s\t%s$' "$1" "$2")" "$T/home/.pulumi-statedb/import-ledger.tsv"; }
out_has() { grep -qF -- "$1" "$T/out.txt"; }
sdb_stack() { printf '%s' "$T/fake/backends/$SDB_TAG/stacks/acme/$1.json"; }
calls_to() { awk -F'\t' -v b="$1" '$2 == b' "$T/fake/calls.log"; }

echo "auto-detected migration of a repository"
setup
run --projects-root . --yes
check "exits 0" [ "$status" = 0 ]
check "reports three imports" out_has "imported 3, skipped 0, failed 0"
check "skips node_modules" bash -c "! grep -q ignored '$T/out.txt'"
check "detects the target from the statedb login" out_has "$SDB ($T/home/.pulumi-statedb/credentials.json .current)"
check "detects both orgs" out_has "org  acme (org get-default)"
for s in web/dev web/prod db/dev; do
  check "ledger marks acme/$s done" ledger_has "acme/$s" "done"
  check "acme/$s is bound to statedb's secret service" \
    [ "$(jq -r '.deployment.secrets_providers.state | "\(.url) \(.owner)"' "$(sdb_stack "$s")")" = "$SDB acme" ]
done
check "copies only repository tags" jq -e '. == {"vcs:kind":"gitlab.com","vcs:owner":"team","vcs:repo":"infra","vcs:root":"services/db"}' "$(sdb_stack db/dev).tags"
check "maps legacy GitHub tags" jq -e '. == {"vcs:kind":"github.com","vcs:owner":"team","vcs:repo":"app"}' "$(sdb_stack web/dev).tags"
check "leaves untagged stacks alone" [ ! -e "$(sdb_stack web/prod).tags" ]
check "secrets survive" [ "$(jq -r '.deployment.resources[1].outputs.result.plaintext' "$(sdb_stack web/dev)")" = '"pw-web-dev"' ]
check "config secrets are re-encrypted by statedb" \
  bash -c "[ \$(grep -c 'enc:$SDB_TAG:' '$T/repo/web/Pulumi.dev.yaml') = 2 ] && ! grep -q 'enc:$CLOUD_TAG:' '$T/repo/web/Pulumi.dev.yaml'"
check "plain config is untouched" grep -qx '  web:region: us-east-1' "$T/repo/web/Pulumi.dev.yaml"
check "a timestamped backup keeps the Cloud ciphertext" \
  bash -c "grep -q 'enc:$CLOUD_TAG:' '$T'/repo/web/Pulumi.dev.yaml.bak.*"
check "values with a leading dash or trailing newline round-trip" \
  bash -c "PULUMI_HOME='$T/home/.pulumi-statedb' PULUMI_BACKEND_URL='$SDB' PULUMI_ACCESS_TOKEN=sdb-tok FAKE_ROOT='$T/fake' \
    '$T/bin/pulumi' --non-interactive -C '$T/repo/web' config --stack acme/web/dev --show-secrets --json |
    jq -e '.[\"web:apiKey\"].value == \"-starts-with-dash\" and .[\"web:cert\"].value == \"line one\nline two\n\"' >/dev/null"
check "the ambient token never reaches a child call" bash -c "! grep -q leaked '$T/fake/calls.log'"
check "every call is non-interactive" bash -c "! cut -f4 '$T/fake/calls.log' | grep -v '^--non-interactive '"
check "Cloud calls use only the Cloud home and token" \
  bash -c "[ -z \"\$(awk -F'\t' -v b='$CLOUD' '\$2 == b && (\$1 != \"$T/home/.pulumi\" || \$3 != \"cloud-tok\")' '$T/fake/calls.log')\" ]"
check "statedb calls use only the statedb home and token" \
  bash -c "[ -z \"\$(awk -F'\t' -v b='$SDB' '\$2 == b && (\$1 != \"$T/home/.pulumi-statedb\" || \$3 != \"sdb-tok\")' '$T/fake/calls.log')\" ]"
check "Pulumi Cloud is only read" bash -c "! awk -F'\t' -v b='$CLOUD' '\$2 == b {print \$4}' '$T/fake/calls.log' | grep -Eq 'stack (init|import|select)|config set|login'"
check "scratch space is removed" bash -c "[ -z \"\$(ls -A '$T/tmp')\" ]"

echo "re-run skips finished stacks"
: >"$T/fake/calls.log"
run --projects-root . --yes
check "exits 0" [ "$status" = 0 ]
check "reports three skips" out_has "imported 0, skipped 3, failed 0"
check "nothing is imported" bash -c "! grep -q 'stack import' '$T/fake/calls.log'"

echo "ciphertext left after --show-secrets is refused"
cloud_stack web staging "pw" ciphertext
run --projects-root . --yes
check "exits 1" [ "$status" = 1 ]
check "ledger records failed-ciphertext" ledger_has acme/web/staging failed-ciphertext
check "the stack is never created in statedb" [ ! -e "$(sdb_stack web/staging)" ]
check "the report lists the failure" out_has "acme/web/staging: 1 value(s) still encrypted"

echo "verification catches a bad round trip"
setup
EXTRA_ENV=("FAKE_CORRUPT_EXPORT=$SDB acme/db/dev")
run --projects-root . --yes --stack dev
check "exits 1" [ "$status" = 1 ]
check "ledger records failed-verify" ledger_has acme/db/dev failed-verify
check "the reason is named" out_has "decrypted secrets differ"
check "the other stack still finishes" ledger_has acme/web/dev "done"
check "--stack filters stacks" bash -c "! grep -q acme/web/prod '$T/out.txt'"
run --projects-root . --yes --stack dev
check "a re-run retries only the failure" out_has "imported 1, skipped 1, failed 0"

echo "--redo after success reads Cloud config from the original YAML"
run --project-dir web --yes --redo --stack dev
check "exits 0" [ "$status" = 0 ]
check "says where the config came from" bash -c "grep -q 'read acme-cloud/web/dev config from Pulumi.dev.yaml.bak.' '$T/out.txt'"
check "verification still passes" out_has "imported 1, skipped 0, failed 0"

echo "secrets that exported as null are refused"
cloud_stack web qa "unused" undecrypted
run --project-dir web --yes --stack qa
check "exits 1" [ "$status" = 1 ]
check "ledger records failed-decrypt" ledger_has acme/web/qa failed-decrypt
check "the stack is never created in statedb" [ ! -e "$(sdb_stack web/qa)" ]
run --project-dir web --yes --stack qa --allow-null-secrets
check "--allow-null-secrets accepts them" ledger_has acme/web/qa "done"

echo "dry run writes nothing"
setup
before=$(cat "$T"/repo/web/Pulumi.*.yaml | cksum)
run --projects-root . --dry-run
check "exits 0" [ "$status" = 0 ]
check "no statedb writes" bash -c "! awk -F'\t' -v b='$SDB' '\$2 == b {print \$4}' '$T/fake/calls.log' | grep -Eq 'stack (init|import)|config set'"
check "YAML is unchanged" [ "$before" = "$(cat "$T"/repo/web/Pulumi.*.yaml | cksum)" ]
check "ledger is empty" [ ! -s "$T/home/.pulumi-statedb/import-ledger.tsv" ]
check "scratch space is removed" bash -c "[ -z \"\$(ls -A '$T/tmp')\" ]"

echo "tokens from the environment only"
setup
rm "$T/home/.pulumi/credentials.json" "$T/home/.pulumi-statedb/credentials.json"
EXTRA_ENV=(PULUMI_CLOUD_TOKEN=cloud-tok STATEDB_TOKEN=sdb-tok)
run --project-dir web --backend "$SDB/" --source-org acme-cloud --target-org acme --yes --stack dev
check "exits 0" [ "$status" = 0 ]
check "the statedb login is stored for the secret service" \
  [ "$(jq -r --arg u "$SDB" '.accessTokens[$u]' "$T/home/.pulumi-statedb/credentials.json")" = sdb-tok ]
check "the caller's Pulumi home is not touched" [ ! -e "$T/home/.pulumi/credentials.json" ]
check "the trailing slash is dropped" [ "$(jq -r '.deployment.secrets_providers.state.url' "$(sdb_stack web/dev)")" = "$SDB" ]

echo "repository tag failures are retryable"
setup
EXTRA_ENV=("FAKE_TAG_FAILURE=acme/db/dev")
run --project-dir services/db --yes
check "tag failure exits 1" [ "$status" = 1 ]
check "ledger records failed-tags-write" ledger_has acme/db/dev failed-tags-write
run --project-dir services/db --yes
check "retry sets missing tags" ledger_has acme/db/dev done

echo "guards"
setup
run --project-dir web --backend http://statedb.test --yes
check "a URL without /pulumi is refused" out_has "must end in /pulumi"
run --project-dir web
check "a non-terminal without --yes is refused" out_has "pass --yes"
check "nothing was imported" [ ! -e "$(sdb_stack web/dev)" ]
run --project-dir web --stack acme/web/dev --yes
check "--stack must be bare" out_has "bare stack name"
rm "$T/fake/backends/$SDB_TAG/tokens/sdb-tok"
run --project-dir web --yes
check "a rejected token stops before any work" out_has "rejected the token from $T/home/.pulumi-statedb/credentials.json"

echo "--fail-fast stops at the first failure"
setup
cloud_stack db prod "pw" ciphertext
run --project-dir services/db --project-dir web --yes --fail-fast
check "exits 1" [ "$status" = 1 ]
check "stops before the next project" bash -c "! grep -q 'export acme-cloud/web' '$T/out.txt'"

if [ "$failures" -gt 0 ]; then
  echo "migrate.test.sh: $failures check(s) failed" >&2
  echo "--- last output ---" >&2
  cat "$T/out.txt" >&2
  exit 1
fi
echo "migrate.test.sh: all checks passed"
