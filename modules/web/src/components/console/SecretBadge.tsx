import { Lock } from "lucide-react";

import { SdkToneBadge } from "@/components/sdk/controls";

export { isPulumiSecret, PULUMI_SECRET_SIG, PULUMI_SIG_KEY } from "@/lib/pulumi-secrets";

export function SecretBadge() {
  return (
    <SdkToneBadge tone="outline">
      <Lock className="size-3" aria-hidden="true" />
      secret
    </SdkToneBadge>
  );
}
