import { useQuery } from "@tanstack/react-query";

import { api } from "@/lib/api";

export function terraformProjectsKey(org: string | null) {
  return ["terraform-projects", org] as const;
}

/** An organization's Terraform projects; idle while no organization is chosen. */
export function useTerraformProjects(org: string | null) {
  return useQuery({
    queryKey: terraformProjectsKey(org),
    queryFn: () => api.terraformProjects.list(org!),
    enabled: org !== null,
  });
}
