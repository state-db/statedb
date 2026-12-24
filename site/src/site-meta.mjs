// Shared metadata and minimum-version constants for Astro pages, components, and Starlight config.
export const TERRAFORM_MIN_VERSION = "0.3.0";
export const TERRAFORM_AVAILABILITY_LINE = `Terraform and OpenTofu support is in beta and requires statedb ${TERRAFORM_MIN_VERSION} or later.`;

export const SITE_TITLE = "statedb · Self-hosted state for Pulumi, Terraform and OpenTofu";
export const SITE_DESCRIPTION =
  "Self-host state for Pulumi, Terraform and OpenTofu in PostgreSQL. Inspect resources, changes and state history in one web console.";
export const SOCIAL_DESCRIPTION =
  "Run Pulumi, Terraform or OpenTofu on your machine or in CI. Keep state in your PostgreSQL database and inspect changes in the statedb console.";
export const FOOTER_TAGLINE =
  "Self-hosted state and web console for Pulumi, Terraform and OpenTofu.";
