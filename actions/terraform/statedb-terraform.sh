#!/usr/bin/env bash
# Plans a state-db workspace for review, applies a fresh plan only when it makes the same changes
# as the reviewed plan, reports drift on a schedule, and runs pull request sandbox workspaces.
set -euo pipefail

die() {
  echo "statedb: $*" >&2
  exit 1
}

mode=${INPUT_MODE:?mode must be plan, apply, drift, or destroy-sandbox}
host=${INPUT_HOSTNAME:?hostname is required}
org=${INPUT_ORGANIZATION:?organization is required}
workspace=${INPUT_WORKSPACE:-}
token=${INPUT_TOKEN:?token is required}
cli=${INPUT_CLI:-terraform}
comment=${INPUT_COMMENT:-true}
lock=${INPUT_LOCK:-true}
plan_id=${INPUT_PLAN_ID:-}
sandbox=${INPUT_SANDBOX:-false}
template=${INPUT_WORKSPACE_TEMPLATE:-pr-\{owner\}_\{repo\}-\{number\}}
project=${INPUT_PROJECT:-}
github_token=${INPUT_GITHUB_TOKEN:-}
read -r -a plan_args <<<"${INPUT_PLAN_ARGS:-}"
api=${STATEDB_URL:-https://$host}
server_url=${GITHUB_SERVER_URL:-https://github.com}
server_url=${server_url%/}
github_api=${GITHUB_API_URL:-https://api.github.com}
github_api=${github_api%/}
# The repository's host, which is not github.com on GitHub Enterprise Server.
vcs_host=${server_url#*://}
vcs_host=${vcs_host%%/*}
vcs_host=${vcs_host%:443}
repository=${GITHUB_REPOSITORY:-}
event=${GITHUB_EVENT_PATH:-/dev/null}
event_name=${GITHUB_EVENT_NAME:-}

case $cli in
  terraform) client=terraform ;;
  tofu) client=opentofu ;;
  *) die "cli must be terraform or tofu" ;;
esac
case $mode in
  plan | apply | drift) ;;
  destroy-sandbox) sandbox=true ;;
  *) die "mode must be plan, apply, drift, or destroy-sandbox" ;;
esac
case $sandbox in
  true) [[ $mode != drift ]] || die "drift mode does not run in a sandbox" ;;
  false) [[ -n $workspace ]] || die "workspace is required" ;;
  *) die "sandbox must be true or false" ;;
esac
if [[ -n $plan_id ]]; then
  [[ $mode == apply && $sandbox == false ]] || die "plan-id promotes a plan in apply mode only"
  [[ $plan_id =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] \
    || die "plan-id must be a state-db plan id"
fi
case $lock in
  true) lock_args=(-lock-timeout=5m) ;;
  false)
    [[ $mode != apply && $mode != destroy-sandbox ]] || die "$mode mode always locks; remove lock: false"
    lock_args=(-lock=false)
    ;;
  *) die "lock must be true or false" ;;
esac
# A refresh-only plan that is never applied writes no state, so it needs no lock.
[[ $mode == drift ]] && lock_args=(-lock=false)
command -v jq >/dev/null || die "jq is required"
command -v curl >/dev/null || die "curl is required"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# The CLI reads TF_TOKEN_<host>; a host with a port has no such variable, so it gets a config file.
if [[ -z ${TF_CLI_CONFIG_FILE:-} ]]; then
  if [[ $host == *:* ]]; then
    printf 'credentials "%s" {\n  token = "%s"\n}\n' "$host" "$token" >"$work/cli.tfrc"
    export TF_CLI_CONFIG_FILE=$work/cli.tfrc
  else
    name=${host//-/__}
    export "TF_TOKEN_${name//./_}=$token"
  fi
fi

uri() {
  jq -rn --arg value "$1" '$value | @uri'
}

repo_query="repository=$repository&vcs-host=$(uri "$vcs_host")"

# The run that records each plan, apply and drift check; state-db keeps it only as a run link.
run_url=""
ci_query=""
if [[ -n ${GITHUB_RUN_ID:-} && -n $repository ]]; then
  run_url="$server_url/$repository/actions/runs/$GITHUB_RUN_ID"
  run_url+="/attempts/${GITHUB_RUN_ATTEMPT:-1}"
  ci_query="&run-url=$(uri "$run_url")&workflow=$(uri "${GITHUB_WORKFLOW:-}")"
  ci_query+="&job=$(uri "${GITHUB_JOB:-}")"
fi

# Calls the TFE API; writes the response to $work/response and the status to $status.
tfe() {
  local method=$1 path=$2
  shift 2
  status=$(curl -sS -o "$work/response" -w '%{http_code}' -X "$method" \
    -H "Authorization: Bearer $token" "$@" "$api/tfe/api/v2/$path")
}

statedb() {
  local path=$1
  shift
  tfe POST "organizations/$org/workspaces/$workspace/$path" "$@"
}

refusal() {
  jq -r '.errors[0].detail // empty' "$work/response" 2>/dev/null || cat "$work/response"
}

github() {
  local method=$1 path=$2
  shift 2
  curl -sS --fail-with-body -X "$method" \
    -H "Authorization: Bearer $github_token" \
    -H "Accept: application/vnd.github+json" \
    "$@" "$github_api/$path"
}

output() {
  if [[ -n ${GITHUB_OUTPUT:-} ]]; then
    echo "$1=$2" >>"$GITHUB_OUTPUT"
  fi
}

# The pull request the event or the pull-request input names, or empty.
event_pull_request() {
  local pr from_event
  from_event=$(jq -r '.pull_request.number
    // (if .issue.pull_request then .issue.number else empty end) // empty' "$event")
  pr=${INPUT_PULL_REQUEST:-$from_event}
  [[ -z $pr || $pr =~ ^[1-9][0-9]*$ ]] || die "pull-request must be a pull request number"
  # The fork check reads the pull request named here, so it must be the one the event checked out.
  [[ -z $from_event || $pr == "$from_event" ]] \
    || die "pull-request #$pr is not the event's pull request #$from_event"
  echo "$pr"
}

# Pull request $1 as GitHub returns it now.
live_pull_request() {
  [[ -n $github_token ]] || die "github-token is required to read pull request #$1"
  github GET "repos/$repository/pulls/$1"
}

# Pull request $1, from the event when it carries it.
pull_request_json() {
  if [[ $(jq -r '.pull_request.number // empty' "$event") == "$1" ]]; then
    jq '.pull_request' "$event"
  else
    live_pull_request "$1"
  fi
}

# Fork pull requests run code their authors control, so they never reach a deploy token.
refuse_fork() {
  local head base
  head=$(jq -r '.head.repo.full_name // empty' <<<"$1")
  base=$(jq -r '.base.repo.full_name // empty' <<<"$1")
  [[ -n $head && $head == "$base" ]] || die "refusing to run for a pull request from a fork"
}

plan() {
  "$cli" init -input=false
  # A preview-only token cannot lock, so a pull request plan may skip the lock.
  "$cli" plan -input=false "${lock_args[@]}" -out="$work/tfplan" "${plan_args[@]}"
  # Only the change sections leave the runner; the rest repeats variables and state in plaintext.
  # A plan with nothing in it omits both, which the server reads as not being a plan.
  "$cli" show -json "$work/tfplan" >"$work/show.json"
  jq 'with_entries(select(.key | IN("format_version", "terraform_version",
      "resource_changes", "output_changes")))
    | .resource_changes //= [] | .output_changes //= {}' "$work/show.json" >"$work/plan.json"
  # An -invoke plan holds only action_invocations, which would read as a plan with nothing in it.
  if ! plan_changes \
    && jq -e '(.action_invocations // []) | length > 0' "$work/show.json" >/dev/null; then
    die "the plan only invokes actions, which state-db neither reviews nor records;" \
      "run it outside this action"
  fi
  rm -f "$work/show.json"
}

# Applying a plan without changes writes no state, so there is no apply to record.
plan_changes() {
  jq -e '[(.resource_changes // [])[]
      | (.change.actions | . != ["no-op"] and . != [])
        or .change.importing != null or .previous_address != null]
    + [(.output_changes // {})[] | .actions != ["no-op"]] | any' "$work/plan.json" >/dev/null
}

upload() {
  statedb "plans?cli=$client&$1$ci_query" -H "Content-Type: application/json" \
    --data-binary "@$work/plan.json"
}

marker() {
  echo "<!-- statedb-plan:$org/$workspace -->"
}

# The id and body of this workspace's report on pull request $1, or nothing.
existing_comment() {
  local page=1 batch match found=""
  while :; do
    batch=$(github GET "repos/$repository/issues/$1/comments?per_page=100&page=$page") || return 1
    match=$(jq -c --arg marker "$(marker)" \
      '[.[] | select(.body | startswith($marker))] | last // empty' <<<"$batch")
    [[ -n $match ]] && found=$match
    (($(jq length <<<"$batch") == 100)) || break
    page=$((page + 1))
  done
  echo "$found"
}

# Posts $2 as this workspace's report on pull request $1, replacing its previous report.
# $3 is the report existing_comment found, when the caller already has it.
write_comment() {
  local pr=$1 body existing=${3-}
  body=$(jq -n --arg body "$2" '{body: $body}')
  [[ $# -ge 3 ]] || existing=$(existing_comment "$pr") || return 1
  existing=$(jq -r '.id // empty' <<<"$existing")
  if [[ -n $existing ]]; then
    github PATCH "repos/$repository/issues/comments/$existing" -d "$body" >/dev/null
  else
    github POST "repos/$repository/issues/$pr/comments" -d "$body" >/dev/null
  fi
}

post_comment() {
  write_comment "$1" "$(marker)"$'\n'"$(jq -r '.data.attributes.report' "$work/response")"
}

# Adds the apply of commit $4 under the plan report on pull request $1.
post_applied() {
  local pr=$1 note previous found
  [[ $comment == true && -n $github_token ]] || return 0
  # The comment may hold a newer head's report by now, so the note names the commit it applied.
  note="**Applied** \`${4:0:7}\` as [state v$2]($3)"
  [[ -n $run_url ]] && note+=" by [CI run]($run_url)"
  found=$(existing_comment "$pr") || return 1
  previous=$(jq -r '.body // empty' <<<"$found")
  write_comment "$pr" "${previous:-$(marker)}"$'\n\n'"$note" "$found"
}

# Applies the saved plan and records the apply against plan $1 with the extra query $2.
apply_plan() {
  local plan=$1 query=$2 root prior
  if ! plan_changes; then
    echo "statedb: the plan makes no changes; nothing to apply"
    applied_version=""
    return 0
  fi
  # The link names the state the apply starts from, so it records this job's apply and no other.
  tfe GET "organizations/$org/workspaces/$workspace"
  [[ $status == 200 ]] || die "reading workspace $workspace failed ($status): $(refusal)"
  prior=$(jq -r '.data.relationships["current-state-version"].data.id // "none"' "$work/response")
  "$cli" apply -input=false -lock-timeout=5m "$work/tfplan"
  # The console groups workspaces by the repository and directory their configuration lives in.
  root=""
  if [[ -n ${GITHUB_WORKSPACE:-} && $PWD == "$GITHUB_WORKSPACE"/* ]]; then
    root=${PWD#"$GITHUB_WORKSPACE"/}
  fi
  query="prior-state-version=$prior&$repo_query&root=$(uri "$root")&$query$ci_query"
  statedb "plans/$plan/apply?$query"
  [[ $status == 201 ]] || die "apply succeeded but was not recorded ($status): $(refusal)"
  applied_console="$api$(jq -r '.data.links.console' "$work/response")"
  applied_version=$(jq -r '.data.attributes.version' "$work/response")
  output console-url "$applied_console"
}

# Resolves the sandbox name for pull request $1 from the template and refuses any other name.
sandbox_name() {
  local pr=$1 resolved prefix suffix name
  [[ $template == *"{number}"* ]] || die "workspace-template must contain {number}"
  if [[ $template == *"{owner}"* || $template == *"{repo}"* ]]; then
    [[ -n $repository ]] || die "GITHUB_REPOSITORY is required to name the sandbox"
  fi
  resolved=${template//"{owner}"/${repository%%/*}}
  resolved=${resolved//"{repo}"/${repository#*/}}
  prefix=${resolved%%"{number}"*}
  suffix=${resolved#*"{number}"}
  [[ $prefix$suffix =~ ^[A-Za-z0-9._-]*$ && $prefix$suffix != *"{number}"* ]] \
    || die "workspace-template must be a workspace name with one {number}"
  name=$prefix$pr$suffix
  ((${#name} <= 100)) || die "sandbox name $name is longer than 100 characters"
  if [[ -n $workspace && $workspace != "$name" ]]; then
    die "workspace $workspace is not the sandbox $name that $template names for #$pr"
  fi
  echo "$name"
}

# The id of Terraform project $1, or empty.
find_project() {
  tfe GET "organizations/$org/projects?filter%5Bnames%5D=$(uri "$1")"
  [[ $status == 200 ]] || die "listing projects failed ($status): $(refusal)"
  jq -r '.data[0].id // empty' "$work/response"
}

# The id of Terraform project $1, created when it does not exist.
project_id() {
  local id post_status post_refusal
  id=$(find_project "$1") || exit 1
  if [[ -z $id ]]; then
    tfe POST "organizations/$org/projects" -H "Content-Type: application/vnd.api+json" \
      -d "$(jq -n --arg name "$1" '{data: {type: "projects", attributes: {name: $name}}}')"
    if [[ $status == 201 ]]; then
      id=$(jq -r '.data.id' "$work/response")
    else
      post_status=$status
      post_refusal=$(refusal)
      # A concurrent job may have created it first.
      id=$(find_project "$1") || exit 1
      [[ -n $id ]] || die "could not create project '$1' (HTTP $post_status): $post_refusal"
    fi
  fi
  echo "$id"
}

# The CLI does not create a workspace that TF_WORKSPACE names, so the sandbox is created first.
create_sandbox() {
  tfe GET "organizations/$org/workspaces/$workspace"
  [[ $status == 200 ]] && return 0
  [[ $status == 404 ]] || die "reading workspace $workspace failed ($status): $(refusal)"
  local body project_ref post_status post_refusal
  body=$(jq -n --arg name "$workspace" '{data: {type: "workspaces", attributes: {name: $name}}}')
  if [[ -n $project ]]; then
    project_ref=$(project_id "$project") || exit 1
    body=$(jq --arg id "$project_ref" \
      '.data.relationships.project.data = {type: "projects", id: $id}' <<<"$body")
  fi
  tfe POST "organizations/$org/workspaces" -H "Content-Type: application/vnd.api+json" -d "$body"
  if [[ $status != 201 ]]; then
    post_status=$status
    post_refusal=$(refusal)
    # A concurrent job may have created it first.
    tfe GET "organizations/$org/workspaces/$workspace"
    [[ $status == 200 ]] \
      || die "creating sandbox $workspace failed (HTTP $post_status): $post_refusal"
  fi
  echo "statedb: created sandbox workspace $workspace"
}

# Compares state with the real infrastructure. Only the drift sections leave the runner, with
# sensitive values replaced.
drift_check() {
  local arg inherited
  read -r -a inherited <<<"${TF_CLI_ARGS:-} ${TF_CLI_ARGS_plan:-}"
  for arg in "${plan_args[@]}" "${inherited[@]}"; do
    # A partial check would report the whole workspace in sync while skipping part of it.
    case ${arg#-} in
      -target* | target* | -exclude* | exclude*)
        die "drift mode checks the whole workspace; remove $arg" ;;
    esac
  done
  "$cli" init -input=false
  local code=0
  "$cli" plan -input=false -refresh-only -detailed-exitcode "${lock_args[@]}" \
    -out="$work/tfplan" "${plan_args[@]}" || code=$?
  [[ $code == 0 || $code == 2 ]] || die "refresh-only plan failed (exit $code)"
  # Either side's mark hides a value on both sides; arrays whose marks differ are hidden whole.
  "$cli" show -json "$work/tfplan" | jq '
    def anyTrue:
      if type == "boolean" then .
      elif type == "object" or type == "array" then any(.[]; anyTrue)
      else false end;
    def at($k): if type == "object" then .[$k] else null end;
    def union($a; $b):
      if $a == $b then $a
      elif $a == true or $b == true then true
      elif ($a | type) == "array" or ($b | type) == "array" then ($a | anyTrue) or ($b | anyTrue)
      elif ($a | type) == "object" or ($b | type) == "object" then
        reduce ([$a, $b][] | select(type == "object") | keys[] ) as $k ({};
          .[$k] = union($a | at($k); $b | at($k)))
      else false end;
    def mask($s):
      if $s == true then "[secret]"
      elif ($s | type) == "object" and type == "object" then
        . as $v | reduce keys[] as $k ($v; .[$k] |= mask($s[$k]))
      elif ($s | type) == "array" and type == "array" then
        . as $v | reduce range(0; length) as $i ($v; .[$i] |= mask($s[$i]))
      elif $s | anyTrue then "[secret]"
      else . end;
    def masked: union(.before_sensitive; .after_sensitive) as $m
      | (if .before != null then .before |= mask($m) else . end)
      | (if .after != null then .after |= mask($m) else . end);
    with_entries(select(.key | IN("format_version", "terraform_version",
      "resource_drift", "output_changes")))
    | if has("resource_drift") then .resource_drift |= map(.change |= masked) else . end
    | if has("output_changes") then .output_changes |= map_values(masked) else . end' \
    >"$work/plan.json"
}

pr=$(event_pull_request)
# Every event but a push can run a fork's code with the token, so a fork's pull request is refused.
pull=""
if [[ -n $pr && $event_name != push ]]; then
  pull=$(pull_request_json "$pr")
  refuse_fork "$pull"
fi

if [[ $mode == drift ]]; then
  drift_check
  query="cli=$client"
  [[ -n ${GITHUB_SHA:-} ]] && query+="&commit=$GITHUB_SHA"
  # The run and attempt name the check within its repository and host, so a retried upload returns
  # the first one.
  if [[ -n ${GITHUB_RUN_ID:-} ]]; then
    query+="&run=$GITHUB_RUN_ID-${GITHUB_RUN_ATTEMPT:-1}"
    [[ -n $repository ]] && query+="&$repo_query"
  fi
  statedb "drift-checks?$query$ci_query" -H "Content-Type: application/json" \
    --data-binary "@$work/plan.json"
  [[ $status == 201 ]] || die "drift check upload failed ($status): $(cat "$work/response")"
  drifted=$(jq -r '.data.attributes.drifted' "$work/response")
  console="$api$(jq -r '.data.links.console' "$work/response")"
  output drift-check-id "$(jq -r '.data.id' "$work/response")"
  output console-url "$console"
  output drifted "$drifted"
  if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then
    jq -r '.data.attributes.report' "$work/response" >>"$GITHUB_STEP_SUMMARY"
  fi
  if [[ $drifted == true ]]; then
    echo "statedb: drift found: $console"
  else
    echo "statedb: no drift: $console"
  fi
  exit 0
fi

if [[ $sandbox == true ]]; then
  [[ -n $pr ]] || die "a sandbox needs the pull request it belongs to"
  pull=$(pull_request_json "$pr")
  refuse_fork "$pull"
  workspace=$(sandbox_name "$pr")
  output workspace "$workspace"
  # An old job's rerun never recreates a closed pull request's sandbox or removes an open one's.
  state=$(live_pull_request "$pr" | jq -r '.state')
  if [[ $mode == destroy-sandbox ]]; then
    if [[ $state == open ]]; then
      echo "statedb: pull request #$pr is open; leaving sandbox $workspace"
      exit 0
    fi
    tfe GET "organizations/$org/workspaces/$workspace"
    if [[ $status == 404 ]]; then
      echo "statedb: sandbox $workspace does not exist; nothing to destroy"
      exit 0
    fi
    [[ $status == 200 ]] || die "reading workspace $workspace failed ($status): $(refusal)"
    export TF_WORKSPACE=$workspace
    [[ -n $project ]] && export TF_CLOUD_PROJECT=$project
    "$cli" init -input=false
    "$cli" destroy -auto-approve -input=false -lock-timeout=5m "${plan_args[@]}"
    # Safe delete refuses a workspace whose state still tracks resources.
    tfe POST "organizations/$org/workspaces/$workspace/actions/safe-delete"
    [[ $status == 204 ]] || die "sandbox $workspace was not deleted ($status): $(refusal)"
    echo "statedb: destroyed and deleted sandbox $workspace"
    exit 0
  fi
  [[ $state == open ]] || die "pull request #$pr is $state; not using its sandbox $workspace"
  create_sandbox
  export TF_WORKSPACE=$workspace
  [[ -n $project ]] && export TF_CLOUD_PROJECT=$project
fi

if [[ $mode == plan ]]; then
  commit=$(jq -r '.pull_request.head.sha // empty' "$event")
  # A comment or dispatch event's GITHUB_SHA is the default branch, not the pull request's head.
  if [[ -z $commit && -n $pull ]]; then
    commit=$(jq -r '.head.sha' <<<"$pull")
  fi
  commit=${commit:-${GITHUB_SHA:-}}
  plan
  query="commit=$commit&$repo_query"
  [[ -n $pr ]] && query+="&pull-request=$pr"
  upload "$query"
  [[ $status == 201 ]] || die "plan upload failed ($status): $(cat "$work/response")"
  output plan-id "$(jq -r '.data.id' "$work/response")"
  output console-url "$api$(jq -r '.data.links.console' "$work/response")"
  if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then
    jq -r '.data.attributes.report' "$work/response" >>"$GITHUB_STEP_SUMMARY"
  fi
  if [[ $comment == true && -n $pr && -n $github_token \
    && $(jq -r '.data.attributes["report-queued"]' "$work/response") != true ]]; then
    post_comment "$pr"
  fi
  echo "statedb: plan recorded: $api$(jq -r '.data.links.console' "$work/response")"
  exit 0
fi

# A sandbox has no review: its plan is recorded on the pull request and applied as made.
if [[ $sandbox == true ]]; then
  commit=$(jq -r '.head.sha' <<<"$pull")
  plan
  upload "commit=$commit&$repo_query&pull-request=$pr"
  [[ $status == 201 ]] || die "plan upload failed ($status): $(cat "$work/response")"
  recorded=$(jq -r '.data.id' "$work/response")
  output plan-id "$recorded"
  if [[ $comment == true && -n $github_token \
    && $(jq -r '.data.attributes["report-queued"]' "$work/response") != true ]]; then
    post_comment "$pr"
  fi
  apply_plan "$recorded" "commit=$commit&pull-request=$pr"
  [[ -n $applied_version ]] && post_applied "$pr" "$applied_version" "$applied_console" "$commit"
  echo "statedb: applied sandbox $workspace"
  exit 0
fi

# Notes on pull request $1 and in the step summary which apply already applied the reviewed plan.
already_applied() {
  local pr=$1 version console run applied note previous
  version=$(jq -r '.data.attributes["applied-version"] // empty' "$work/response")
  if [[ -z $version ]]; then
    echo "statedb: $(refusal); nothing to apply"
    return 0
  fi
  console="$api$(jq -r '.data.links.applied' "$work/response")"
  run=$(jq -r '.data.links["applied-ci-run"] // empty' "$work/response")
  applied=$(jq -r '.data.attributes["applied-commit"] // empty' "$work/response")
  note="Already applied"
  [[ -n $applied && $applied != "${commit:-}" ]] && note+=" before merge"
  note+=" as [state v$version]($console)"
  [[ -n $run ]] && note+=" by [CI run]($run)"
  echo "statedb: the plan reviewed on pull request #$pr was already applied as state v$version: $console"
  output console-url "$console"
  if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then
    echo "$note" >>"$GITHUB_STEP_SUMMARY"
  fi
  [[ $comment == true && -n $github_token ]] || return 0
  # The merge applied nothing, so a failed comment only warns.
  if ! (
    found=$(existing_comment "$pr") || exit 1
    previous=$(jq -r '.body // empty' <<<"$found")
    # A rerun of the job finds its note already there.
    [[ $previous == *"$note"* ]] && exit 0
    write_comment "$pr" "${previous:-$(marker)}"$'\n\n'"$note" "$found"
  ); then
    echo "::warning::statedb: could not update the pull request comment"
  fi
}

# A push while the job planned leaves the reviewed head behind, so the pull request is read again.
recheck_head() {
  local now sha
  now=$(live_pull_request "$pr")
  [[ $(jq -r '.state' <<<"$now") == open && $(jq -r '.merged // false' <<<"$now") != true ]] \
    || die "pull request #$pr closed while the job planned; not applying"
  sha=$(jq -r '.head.sha' <<<"$now")
  [[ $sha == "$expect_head" ]] \
    || die "pull request #$pr's head moved to ${sha:0:7} after the job's checkout; not applying"
}

# The pull request head the job's code is at; $1 is the head the pull request has now. A
# pull_request event is checked out at the commit it names. Any other event leaves the commit to
# the workflow, so it is read from the checkout; a checkout of the pull request's merge ref counts
# as the head it merges.
checked_out_head() {
  local sha
  if [[ $event_name == pull_request ]]; then
    sha=$(jq -r '.pull_request.head.sha // empty' "$event")
    [[ -n $sha ]] || die "the pull_request event names no head commit"
    echo "$sha"
    return
  fi
  sha=$(git rev-parse --verify HEAD 2>/dev/null) \
    || die "applying before merge on a $event_name event needs a git checkout of the pull request in the working directory"
  [[ $(git rev-parse --verify -q "HEAD^2" 2>/dev/null) == "$1" ]] && sha=$1
  echo "$sha"
}

# Applies a fresh plan that matches the reviewed plan query $1 names; $2 records the apply.
verify_and_apply() {
  plan
  # A check claims the reviewed plan, so a pull request that changed while planning is not checked.
  [[ -n ${expect_head:-} ]] && recheck_head
  upload "verify=true&$1"
  if [[ $status == 409 && $(jq -r '.errors[0].title' "$work/response") == "plan already applied" \
    && -n $pr ]]; then
    # Changes beyond the applied plan were never reviewed.
    if plan_changes; then
      die "$(refusal), but this commit plans further changes; review them in a new pull request"
    fi
    already_applied "$pr"
    exit 0
  fi
  [[ $status == 201 ]] || die "not applying: $(refusal) ($status)"
  local verified
  verified=$(jq -r '.data.id' "$work/response")
  [[ -n ${expect_head:-} ]] && recheck_head
  output plan-id "$verified"
  apply_plan "$verified" "$2"
  echo "statedb: applied the plan reviewed $3${applied_console:+: $applied_console}"
}

if [[ -n $plan_id ]]; then
  commit=${GITHUB_SHA:-}
  pr=""
  verify_and_apply "plan=$plan_id&commit=$commit&$repo_query" "commit=$commit" \
    "as plan $plan_id"
  exit 0
fi

# The event's copy may predate an environment approval, so the pull request is read again.
if [[ -n $pr && $event_name != push ]]; then
  pull=$(live_pull_request "$pr")
  # This job's checkout may predate the merge, so only the merge commit's push applies it.
  [[ $(jq -r '.merged // false' <<<"$pull") != true ]] \
    || die "pull request #$pr is merged; the push of its merge commit applies it"
  [[ $(jq -r '.state' <<<"$pull") == open ]] || die "pull request #$pr is closed without merging"
  refuse_fork "$pull"
  head=$(jq -r '.head.sha' <<<"$pull")
  expect_head=$(checked_out_head "$head")
  [[ $head == "$expect_head" ]] \
    || die "pull request #$pr's head moved to ${head:0:7} after the job's checkout; not applying"
  verify_and_apply "pull-request=$pr&head=$head&commit=$head&$repo_query" \
    "commit=$head&pull-request=$pr" "on #$pr before merge"
  [[ -n ${applied_version:-} ]] \
    && post_applied "$pr" "$applied_version" "$applied_console" "$head"
  exit 0
fi

commit=${GITHUB_SHA:?GITHUB_SHA is required to apply}
if [[ -z $pr ]]; then
  [[ -n $github_token ]] || die "github-token is required to find the merged pull request"
  pr=$(github GET "repos/$repository/commits/$commit/pulls" \
    | jq -r '[.[] | select(.merged_at != null)] | first | .number // empty')
  [[ -n $pr ]] || die "no merged pull request for $commit, so no reviewed plan to apply"
fi
verify_and_apply "pull-request=$pr&commit=$commit&$repo_query" \
  "commit=$commit&pull-request=$pr" "on #$pr"
