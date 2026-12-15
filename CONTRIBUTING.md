# Contributing to state-db

Read this document before you send a pull request.

## License and contributor agreements

state-db is distributed under the [GNU Affero General Public License v3.0 only](LICENSE), identified as `AGPL-3.0-only`.

Contributors retain copyright in their Contributions. The project requires a broad contributor agreement so the named Steward can maintain, distribute, sublicense, and relicense the Project in the future.

Individuals accept the [ICLA](CLA.md). Organizations that own Contributions accept the [CCLA](CCLA.md).

Follow the repository-local process in [CLA_ACCEPTANCE.md](CLA_ACCEPTANCE.md). A checkbox is not sufficient. The maintainer must add the complete acceptance record to `signatures/v1/cla.json` before merge.

If you cannot accept the applicable agreement, open an issue that describes the requested change. A maintainer can decide whether to implement it independently.

## Before you start

For a non-trivial change, open an issue first. Agreement on the design prevents unnecessary work.

## Development workflow

Install the local prerequisites and inspect the environment:

```
brew install mise lima
mise trust mise.toml
./dev doctor
```

Use the credential-free quick tier while you work:

```
./dev quick
./dev check
```

Both commands copy the workspace into a Lima VM. The VM has no host mounts, host-gateway access, or host credentials.

Maintainers can publish the result for a commit with Basecamp's local-CI extension:

```
gh extension install basecamp/gh-signoff
./dev signoff
```

`./dev signoff` recreates the VM before the check. It stops if the commit or worktree changes during the run.

Use host commands only for read-only inspection and file edits. Run build and dependency commands through `./dev`.

## Commits and pull requests

These rules replace any default commit or PR format from your editor or coding
agent. Write in a plain, terse maintainer voice. Describe the end state—what
the change does and why—and leave out iteration history, earlier attempts, and
review round-trips.

### Commit messages

- **Subject:** Imperative mood, sentence case, one change, at most 65
  characters (GitHub appends ` (#NNN)` on squash), no trailing period, and no
  conventional-commit prefixes (`feat:`, `chore:`). If the subject needs "and"
  or a comma, name the primary change or split the commit.
- **Body:** Write a body only when it states something a reviewer cannot learn
  from the diff: a failure mode, a Pulumi CLI quirk, or an external constraint.
  If a sentence names a file, class, method, or component, or restates the
  subject, delete it; if nothing is left, commit the subject alone. At most 3
  sentences, wrapped at 72 columns.
- **No trailers or inventories:** No bullet lists of touched files or symbols,
  no run-on sentences listing every edit, and no `Co-Authored-By` or
  "Generated with" lines.
- **Review fixes and squash merges:** Prefer a single clean commit on the PR
  branch (amend or rebase review fixes) so squash merges do not concatenate a
  `* commit 1 / * commit 2` list onto `main`. If a branch keeps multiple
  commits, supply a single clean commit message when squash-merging.

Good — subject only:

    Return the default org in the shape the Pulumi CLI reads

Good — subject + why:

    Cap the native heap at 60% of container memory

    Unset, the Serial GC heap can grow to 80% of the container, leaving too
    little room for off-heap memory before the task is OOM-killed. A
    percentage in the entrypoint scales with every deployment's limit.

Avoid — narrating the diff:

    Centralize 401 and 404 handling in the web QueryClient

    Configure QueryCache and MutationCache onError handlers to redirect to
    login on UnauthorizedError, skip query retries on UnauthorizedError and
    NotFoundError, guard and deduplicate login redirects in redirectToLogin,
    handle UnauthorizedError in useRunEvents, and remove redundant per-route
    retry lambdas and useUnauthorizedRedirect.

Write the reason instead:

    Centralize 401 and 404 handling in the web QueryClient

    Routes each handled 401s differently, so a session expiring mid-mutation
    could flash an error toast before redirecting to sign-in.

### Pull request descriptions

- **Title:** Same rules as a commit subject.
- **Body:** Follow `.github/pull_request_template.md`. Keep `## Summary` to
  1–3 sentences stating the problem and the change (plus screenshots for UI
  changes or non-obvious trade-offs when relevant).
- **No diff inventories or log dumps:** Do not list every touched file,
  component, or helper as bullets under `## Summary`, and do not paste raw
  test output.

## Pull request checklist

- [ ] The applicable ICLA or CCLA acceptance record is in `signatures/v1/cla.json`.
- [ ] The pull request explains the reason for the change.
- [ ] Local CI passes with `./dev check`.
- [ ] New behavior has tests where practical.
- [ ] Commit messages and the PR summary follow the rules above.
- [ ] The Contribution does not contain material that you cannot submit under the contributor agreement.
