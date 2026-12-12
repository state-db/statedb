// Static analysis for the console SPA, complementing `tsc --noEmit`: React
// Hook dependency and call-order violations, mishandled promises, and the
// ui-sdk component rules in AGENTS.md. Enforced by `./dev quick` and `./dev check`.
import js from "@eslint/js";
import globals from "globals";
import reactHooks from "eslint-plugin-react-hooks";
import tseslint from "typescript-eslint";

const widgetRoles =
  /^(button|listbox|option|menu|menubar|menuitem|menuitemcheckbox|menuitemradio|dialog|alertdialog|tablist|tab|tabpanel|switch|checkbox|radio|radiogroup|slider|spinbutton|searchbox|textbox|toolbar|tree|treeitem|treegrid|combobox|grid|gridcell|separator)$/;

// Files that still use the legacy primitives. A port removes its files from this list.
const legacyFiles = [
  "src/components/ui/**",
  "src/components/console/CopyableId.tsx",
  "src/components/console/DataTable.tsx",
  "src/components/console/ErrorAlert.tsx",
  "src/components/console/OneTimeTokenDialog.tsx",
  "src/components/console/StacksTable.tsx",
  "src/components/console/Timestamp.tsx",
  "src/components/console/WorkspaceExplorer.tsx",
  "src/components/sdk/controls.tsx",
  "src/components/shell/AppShell.tsx",
  "src/components/stack/StackActivityPanel.tsx",
  "src/components/stack/StackHeader.tsx",
  "src/components/stack/StackOutputsPanel.tsx",
  "src/routes/account-tokens.tsx",
  "src/routes/admin-operations.tsx",
  "src/routes/admin-orgs.tsx",
  "src/routes/admin-providers.tsx",
  "src/routes/admin-service-tokens.tsx",
  "src/routes/admin-users.tsx",
  "src/routes/integrations.tsx",
  "src/routes/login.tsx",
  "src/routes/not-found.tsx",
  "src/routes/org-members.tsx",
  "src/routes/run-detail.tsx",
  "src/routes/scoped-stacks.tsx",
  "src/routes/stack-detail.tsx",
];

export default tseslint.config(
  { ignores: ["dist", "node_modules", "scripts"] },
  {
    files: ["**/*.{ts,tsx}"],
    extends: [
      js.configs.recommended,
      // Type-aware, for no-floating-promises and no-misused-promises.
      ...tseslint.configs.recommendedTypeChecked,
      // v7 keeps the eslintrc-shaped configs at the top level; the flat-config
      // equivalents are under .flat.
      reactHooks.configs.flat["recommended-latest"],
    ],
    languageOptions: {
      ecmaVersion: 2022,
      globals: globals.browser,
      parserOptions: {
        projectService: true,
        tsconfigRootDir: import.meta.dirname,
      },
    },
  },
  {
    files: ["src/**/*.{ts,tsx}"],
    rules: {
      "no-restricted-imports": ["error", {
        paths: [
          { name: "sonner", message: "Use @ui-sdk/react/toast." },
          { name: "react-hook-form", message: "Use controlled state with Field invalid." },
          { name: "class-variance-authority", message: "Use sdkButtonClass and the sdk*Class styles." },
          { name: "@ui-sdk/react", message: "Import from the component entry, e.g. @ui-sdk/react/button." },
        ],
        patterns: [
          { group: ["@/components/ui/*", "**/components/ui/*"], message: "Use @ui-sdk/react or an Sdk* wrapper; see modules/web/AGENTS.md." },
          { group: ["@radix-ui/*"], message: "Use @ui-sdk/react." },
          { group: ["@ui-sdk/core/internal/*"], message: "Use the public @ui-sdk/core entries." },
        ],
      }],
      "no-restricted-syntax": ["error",
        {
          selector: "JSXOpeningElement[name.name=/^(button|input|select|textarea)$/]",
          message: "Use the ui-sdk part or Sdk* wrapper for this control.",
        },
        {
          selector: `JSXAttribute[name.name='role'] Literal[value=${widgetRoles}]`,
          message: "Use the ui-sdk component that implements this role.",
        },
      ],
    },
  },
  {
    files: legacyFiles,
    rules: { "no-restricted-imports": "off", "no-restricted-syntax": "off" },
  },
  {
    // TanStack Router signals redirects by throwing a Redirect object from
    // beforeLoad — the framework's control flow, not an error being thrown.
    files: ["src/router.tsx"],
    rules: { "@typescript-eslint/only-throw-error": "off" },
  },
  {
    // api.ts declares `"succeeded" | "failed" | ... | string` unions, where
    // the literals document the values the server sends today while staying
    // open to new ones. TypeScript does collapse the union to `string`, which
    // is what the rule reports.
    files: ["src/lib/api.ts"],
    rules: { "@typescript-eslint/no-redundant-type-constituents": "off" },
  },
);
