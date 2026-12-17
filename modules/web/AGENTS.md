# Web console agent guide

The console is built on `@ui-sdk/react`. Read the `ui-sdk` skill
(`.agents/skills/ui-sdk/SKILL.md`) for component APIs, composition, and agent
support. This file records the console's own choices.

## Components

Use the component listed for each purpose. `Sdk*` wrappers live in
`src/components/sdk/controls.tsx`; their styles are in `src/components/sdk/styles.ts`.

| Purpose | Use |
| --- | --- |
| Action | `Button` with `sdkButtonClass` |
| Navigation | `Button render={<Link />}` |
| Text | `SdkTextField`; pass `error` from app validation |
| Secret | `SdkPasswordField` |
| Search | `SdkSearchField` |
| On/off | `SdkSwitch` |
| Independent options | `SdkCheckbox` |
| Few options | `SdkSegmentedTabs` |
| Popup list | `SdkOptionSelect` |
| Search and pick a value | `Combobox`, as in the add-member dialog |
| Searchable navigation list | `Command` in a `Popover`, as in the admin org switcher |
| Destructive confirmation | `SdkConfirmDialog` |
| Task | `SdkFormDialog`; `onSubmit` returns `false` to stay open |
| Row actions | `Menu` named for its row |
| Side panel | `Drawer`; the phone navigation is a left `Drawer` |
| Panels | `Tabs` |
| Disclosure | `Collapsible` |
| Hierarchy | `Tree` |
| Paging | `SdkPagination` |
| Table | `SdkDataTable`; a column with `sortValue` gets a sort button, and two tables on one page set `sortScope` |
| One-time secret | `OneTimeTokenDialog` |
| Notification | `toast` from `@ui-sdk/react/toast`; `SdkToaster` renders them from `main.tsx` |
| Loading | `SdkSkeleton` |
| Load failure | `SdkLoadError` |
| Notice | `SdkCallout`; the destructive tone announces as an alert |
| Status | `SdkStatusPill` or `SdkToneBadge` |
| Time | `SdkTimestamp` |
| Copy | `SdkCopyButton` |
| Help text | `SdkInfoTooltip` |

Add an `Sdk*` wrapper when the same composition appears on two or more screens,
or when it enforces a naming or agent contract. Otherwise use the ui-sdk part
with the `sdk*Class` styles. Interactive wrappers take a required `label`.

## Imports

- Import each component from its own entry, such as `@ui-sdk/react/select`.
  Never import the package root or `@ui-sdk/core/internal/*`.
- Change a part's element with `render`, not an `as` prop.
- `eslint.config.js` bans `src/components/ui`, `@radix-ui/*`, `sonner`,
  `react-hook-form`, `@tanstack/react-table`, `class-variance-authority`, raw
  `button`/`input`/`select`/`textarea` elements, and hand-written widget roles.
  Do not add shadcn components or the shadcn CLI.

## Names

- Every control has a name that is unique in its scope and starts with a verb:
  "Revoke token ci-deploy".
- Controls inside a row include the row's identity.
- Agents match names by substring, so no name may sit inside another name on
  the same page: a field named "Name" collides with "Sort by Name".
- Icon-only buttons have an `aria-label`.
- Confirm text differs from its trigger text, and dialog titles differ from
  page labels.
- Decorative icons and avatars are `aria-hidden`.

## Agent safety

- The confirming button of a destructive action carries `data-agent-confirm`,
  a sentence built from app state that names the target. `SdkConfirmDialog`
  sets it.
- A control bound to server data writes its new value into the query cache
  when it changes, so the choice shows at once and an agent sees it take.
- Secrets use `SdkPasswordField` (`PasswordInput`) or `data-agent-secret`.
- One-time values sit inside `data-agent-hidden`; their dismiss control sits
  outside it.

## Layout and styling

- One responsive tree. When a viewport needs a different structure, a single
  `useMediaQuery` gate mounts one branch, never both; `AppShell` mounts the
  sidebar or the navigation drawer from `DESKTOP_QUERY`. Tests choose the
  branch with `setMediaMatches` from `src/test/dom.ts`.
- 16px gutter at phone width and no horizontal page scroll.
- Use semantic color tokens. The fixed-depth palette in `src/index.css` is for
  surfaces that stay dark in both themes; a new token needs values for both
  themes and measured contrast.
- Style state from ui-sdk `data-*` attributes. Every custom focusable element
  uses `focusRing`.

## Tests

Each screen has a `*.ui.test.tsx` that drives it through `createAgent()`, as
in `src/routes/stack-detail.ui.test.tsx`:

```tsx
let approveConfirm = false;
const agent = createAgent({ allow: (step) => !step.confirm || approveConfirm });

afterEach(() => {
  cleanup();
  mock.restore();
  approveConfirm = false;
  toast.dismiss();
});
```

Render `<SdkToaster />` beside the screen to assert toast text. Cover: every
snapshot entry is named; one `act` step per control; each
`data-agent-confirm` refused, then allowed; keyboard on switches, checkboxes,
and dialogs, with focus returning to the trigger; required fields submitted
empty; secrets and hidden values absent from `agent.snapshot()`.

`bun run test` shards test files across isolated JSDOM worker processes via
`scripts/run-tests.ts`. Keep test files independent of execution order and free
of cross-file state; forward explicit `bun test` filters with
`bun run test -- <args>`.

## Verification

- `./dev quick` while iterating and `./dev check` before a PR. Never run `bun`
  directly; `./dev web-lock` updates `bun.lock` after a `package.json` change.
- Screenshots: `make pulumi-workbench cmd=app-dev`, then `cmd=fixtures-up`, and
  sign in at `http://localhost:5173` as `admin`, `developer`, or `viewer`.
  Capture 375×812 and 1280×800 in light and dark, and check contrast in hover,
  focus, open, disabled, and invalid states. Stop with `cmd=app-stop`.
