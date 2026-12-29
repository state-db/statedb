import { useQuery } from "@tanstack/react-query";

import { api } from "@/lib/api";
import { cliEndpoints, type CliEndpoints } from "@/lib/cli-endpoints";

export function useCliEndpoints(): CliEndpoints {
  const query = useQuery({
    queryKey: ["cli-connection"],
    queryFn: () => api.cliConnection.get(),
    staleTime: Infinity,
    retry: false,
  });
  return cliEndpoints(query.data?.publicBaseUrl);
}
