import {
  Dialog,
  DialogBackdrop,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
} from "@ui-sdk/react/dialog";

import { SdkCopyButton } from "@/components/sdk/controls";
import { sdkButtonClass, sdkDialogBackdropClass, sdkDialogContentClass } from "@/components/sdk/styles";
import { cn } from "@/lib/utils";

export function OneTimeTokenDialog({
  rawToken,
  title = "Your CLI token",
  description = "Copy it now. statedb cannot show this token again.",
  finalFocus,
  onClose,
}: {
  rawToken: string | null;
  title?: string;
  description?: string;
  finalFocus?: () => HTMLElement | null;
  onClose: () => void;
}) {
  return (
    <Dialog
      open={rawToken !== null}
      dismissible={false}
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <DialogBackdrop className={sdkDialogBackdropClass} />
      <DialogContent finalFocus={finalFocus} className={cn(sdkDialogContentClass, "w-[min(40rem,calc(100vw-2rem))]")}>
        <DialogTitle className="text-lg font-semibold">{title}</DialogTitle>
        <DialogDescription className="mt-1 text-sm text-muted-foreground">{description}</DialogDescription>
        {/* The token is shown to the person only; agents never read it. */}
        <div data-agent-hidden className="mt-4 flex items-center gap-2">
          <code className="min-w-0 flex-1 overflow-x-auto rounded-md border bg-muted px-3 py-2 font-mono text-sm whitespace-nowrap">
            {rawToken}
          </code>
          {rawToken && <SdkCopyButton value={rawToken} label="Copy token" toastMessage="Token copied" />}
        </div>
        <div className="mt-5 flex justify-end">
          <DialogClose className={sdkButtonClass("primary", "md")}>I&apos;ve copied it</DialogClose>
        </div>
      </DialogContent>
    </Dialog>
  );
}
