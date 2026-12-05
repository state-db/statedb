import { Button } from "@ui-sdk/react/button";

import { sdkButtonClass } from "@/components/sdk/styles";

export function StackLoadError({ title, error, onRetry }: { title: string; error: unknown; onRetry: () => void }) {
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-destructive/40 bg-card p-4">
      <div role="alert">
        <p className="text-sm font-semibold text-destructive">{title}</p>
        {error instanceof Error && <p className="mt-1 text-sm text-muted-foreground">{error.message}</p>}
      </div>
      <Button onClick={onRetry} className={sdkButtonClass("outline")}>Retry</Button>
    </div>
  );
}
