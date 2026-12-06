import { SdkLoadError } from "@/components/sdk/controls";

export function StackLoadError({
  title,
  error,
  onRetry,
}: {
  title: string;
  error: unknown;
  onRetry: () => void;
}) {
  return <SdkLoadError title={title} error={error} onRetry={onRetry} />;
}
