## Summary

<!-- 1–3 sentences: what does this PR change, and why? Do not list every touched file or symbol—the diff shows that. -->

## Linked issue

<!-- The issue this addresses, if any. -->

## Manual verification

<!-- One command a reviewer can run through the repository-owned interface. -->

```
./dev check
```

## Checklist

- [ ] My applicable [ICLA](/CLA.md) or [CCLA](/CCLA.md) acceptance is recorded in `signatures/v1/cla.json` with this pull request's Git identities.
- [ ] Build and dependency commands ran through `./dev`; no host credentials or Docker socket were exposed.
- [ ] Local CI passes via `./dev check`.
- [ ] New behavior is covered by tests where practical.
- [ ] Migration files (if any) are numbered sequentially and are idempotent.
- [ ] Commit messages and the PR summary follow [CONTRIBUTING.md](/CONTRIBUTING.md#commits-and-pull-requests).
