// @ts-check
import { readFileSync } from "node:fs";
import { defineConfig } from "astro/config";
import starlight from "@astrojs/starlight";
import remarkReleaseVersion from "./src/remark-release-version.mjs";
import { SITE_DESCRIPTION, SITE_TITLE } from "./src/site-meta.mjs";

// bin/release writes this file in the release commit, which also triggers the site deploy.
const version = readFileSync(new URL("./release-version", import.meta.url), "utf8").trim();

export default defineConfig({
  site: "https://statedb.app",
  // Astro caches rendered pages by config digest, which sees plugin options but not plugin code.
  markdown: { remarkPlugins: [[remarkReleaseVersion, { version }]] },
  integrations: [
    starlight({
      title: "statedb",
      disable404Route: true,
      description: SITE_DESCRIPTION,
      logo: {
        light: "./src/assets/statedb-logo.svg",
        dark: "./src/assets/statedb-logo-dark.svg",
        replacesTitle: true,
      },
      favicon: "/favicon.svg",
      social: [
        {
          icon: "github",
          label: "GitHub",
          href: "https://github.com/state-db/statedb",
        },
      ],
      head: [
        {
          tag: "meta",
          attrs: { property: "og:image", content: "https://statedb.app/og.png" },
        },
        {
          tag: "meta",
          attrs: { property: "og:image:width", content: "1200" },
        },
        {
          tag: "meta",
          attrs: { property: "og:image:height", content: "630" },
        },
        {
          tag: "meta",
          attrs: { property: "og:image:alt", content: SITE_TITLE },
        },
        {
          tag: "meta",
          attrs: { name: "twitter:image", content: "https://statedb.app/og.png" },
        },
        {
          tag: "meta",
          attrs: { name: "twitter:image:alt", content: SITE_TITLE },
        },
      ],
      customCss: [
        "@fontsource-variable/bricolage-grotesque",
        "@fontsource-variable/jetbrains-mono",
        "./src/styles/ocean.css",
        "./src/styles/starlight.css",
      ],
      sidebar: [
        {
          label: "Overview",
          items: [{ label: "What is statedb?", slug: "docs" }],
        },
        {
          label: "Pulumi",
          items: [
            { label: "Pulumi quickstart", slug: "docs/quickstart" },
            { label: "Migrate Pulumi stacks", slug: "docs/migration" },
            { label: "Migrate from Pulumi Cloud", slug: "docs/migrate-from-pulumi-cloud" },
            { label: "PR reports and drift checks", slug: "docs/pulumi/ci" },
          ],
        },
        {
          label: "Terraform and OpenTofu",
          badge: "Beta",
          items: [
            { label: "Terraform and OpenTofu quickstart", slug: "docs/terraform" },
            { label: "Projects and workspaces", slug: "docs/terraform/workspaces" },
            { label: "State and recovery", slug: "docs/terraform/state" },
            { label: "GitHub Actions", slug: "docs/terraform/ci" },
            { label: "Plan promotion", slug: "docs/terraform/promotion" },
            { label: "Pull request sandboxes", slug: "docs/terraform/sandboxes" },
            { label: "Drift detection", slug: "docs/terraform/drift" },
            { label: "CI API", slug: "docs/terraform/api" },
            { label: "The tfe provider", slug: "docs/terraform/provider" },
          ],
        },
        {
          label: "Install",
          items: [
            { label: "Choose an installation", slug: "docs/install" },
            { label: "Kubernetes", slug: "docs/install/kubernetes" },
            { label: "Self-managed", slug: "docs/deployment" },
            { label: "AWS CloudFormation", slug: "docs/install/aws" },
            { label: "Google Cloud", slug: "docs/install/gcp" },
            { label: "Microsoft Azure", slug: "docs/install/azure" },
          ],
        },
        {
          label: "Operate",
          items: [
            { label: "Use the console", slug: "docs/management" },
            { label: "Authentication and access", slug: "docs/authentication" },
            { label: "Operate statedb", slug: "docs/operations" },
          ],
        },
        {
          label: "Reference",
          items: [
            { label: "Architecture", slug: "docs/architecture" },
            { label: "CLI compatibility", slug: "docs/compatibility" },
            { label: "License and notices", slug: "docs/license" },
          ],
        },
      ],
    }),
  ],
});
