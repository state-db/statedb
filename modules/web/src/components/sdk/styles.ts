import { cn } from "@/lib/utils";

export const focusRing =
  "focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring";

export type SdkButtonVariant = "primary" | "secondary" | "outline" | "ghost" | "destructive";
export type SdkButtonSize = "xs" | "sm" | "md" | "icon";

export function sdkButtonClass(
  variant: SdkButtonVariant = "outline",
  size: SdkButtonSize = "sm",
  extra?: string,
) {
  return cn(
    "inline-flex shrink-0 items-center justify-center gap-1.5 rounded-md font-medium no-underline transition-colors select-none cursor-pointer",
    "disabled:pointer-events-none disabled:opacity-50 data-disabled:opacity-50 data-disabled:cursor-not-allowed data-pending:opacity-75",
    focusRing,
    variant === "primary" &&
      "bg-primary text-primary-foreground shadow-xs hover:bg-primary/90",
    variant === "secondary" &&
      "bg-secondary text-secondary-foreground hover:bg-secondary/80",
    variant === "outline" &&
      "border border-border bg-card text-foreground shadow-2xs hover:bg-accent/70",
    variant === "ghost" &&
      "text-muted-foreground hover:bg-accent/70 hover:text-foreground",
    variant === "destructive" &&
      "bg-destructive text-destructive-foreground shadow-xs hover:bg-destructive/90",
    size === "xs" && "h-7 px-2 text-xs",
    size === "sm" && "h-8 px-3 text-xs",
    size === "md" && "h-9 px-3.5 text-sm",
    size === "icon" && "size-7 p-0",
    extra,
  );
}

export const sdkInputGroupClass =
  "flex h-8 items-center gap-1.5 rounded-md border border-input bg-field px-2.5 text-xs shadow-2xs transition-colors has-[input:focus-visible]:border-ring has-[input:focus-visible]:ring-2 has-[input:focus-visible]:ring-ring/25";

export const sdkInputClass =
  "w-full min-w-0 bg-transparent text-xs text-foreground placeholder:text-muted-foreground outline-none disabled:cursor-not-allowed disabled:opacity-50";

export const sdkStandaloneInputClass = cn(
  "h-9 w-full rounded-md border border-input bg-field px-3 text-sm text-foreground shadow-2xs placeholder:text-muted-foreground transition-colors",
  "focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/25 focus-visible:outline-none",
  "data-disabled:cursor-not-allowed data-disabled:opacity-50 data-invalid:border-destructive",
);

export const sdkSelectTriggerClass = cn(
  "inline-flex h-8 items-center justify-between gap-2 rounded-md border border-input bg-field px-2.5 text-xs font-medium text-foreground shadow-2xs transition-colors cursor-pointer",
  "hover:bg-accent/60 data-open:border-ring data-disabled:cursor-not-allowed data-disabled:opacity-50 data-invalid:border-destructive aria-invalid:border-destructive",
  focusRing,
);

export const sdkSelectContentClass =
  "z-50 min-w-(--anchor-width) max-h-(--available-height) overflow-y-auto rounded-lg border border-border bg-popover p-1 text-popover-foreground shadow-lg origin-(--transform-origin) transition-[opacity,scale] duration-120 data-starting-style:scale-95 data-starting-style:opacity-0 data-ending-style:scale-95 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkSelectItemClass =
  "flex items-center justify-between gap-2 rounded-md px-2.5 py-1.5 text-xs text-popover-foreground outline-none select-none cursor-pointer data-highlighted:bg-accent data-selected:font-medium data-disabled:pointer-events-none data-disabled:opacity-50";

export const sdkTooltipContentClass =
  "z-50 max-w-xs rounded-md bg-tooltip px-2.5 py-1.5 text-xs text-tooltip-foreground shadow-md origin-(--transform-origin) transition-[opacity,scale] duration-100 data-starting-style:scale-95 data-starting-style:opacity-0 data-ending-style:scale-95 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkSegmentedClass =
  "relative isolate inline-flex items-center rounded-lg border border-border bg-muted/70 p-0.5";

export const sdkSegmentedIndicatorClass =
  "rounded-md bg-card shadow-xs ring-1 ring-border/80";

export const sdkSegmentedItemClass = cn(
  "relative z-1 inline-flex h-7 items-center gap-1.5 rounded-md px-2.5 text-xs font-medium transition-colors cursor-pointer select-none",
  "text-muted-foreground hover:text-foreground data-checked:text-foreground data-disabled:cursor-not-allowed data-disabled:opacity-45",
  focusRing,
);

export const sdkTabsTabClass = cn(
  "relative inline-flex shrink-0 items-center gap-1.5 px-3 py-2.5 text-xs font-medium transition-colors select-none cursor-pointer",
  "text-muted-foreground hover:text-foreground data-selected:text-foreground data-disabled:cursor-not-allowed data-disabled:opacity-45",
  focusRing,
);

export const sdkTabsIndicatorClass =
  "rounded-full bg-primary";

export const sdkDialogBackdropClass =
  "fixed inset-0 bg-black/55 backdrop-blur-[2px] transition-opacity duration-150 data-starting-style:opacity-0 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkDialogContentClass =
  "fixed inset-0 m-auto h-fit w-[min(32rem,calc(100vw-2rem))] max-h-[85vh] overflow-y-auto rounded-xl border border-border bg-card p-5 text-left text-card-foreground shadow-2xl transition-[opacity,scale] duration-150 data-starting-style:scale-96 data-starting-style:opacity-0 data-ending-style:scale-96 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkPopoverContentClass =
  "z-50 rounded-xl border border-border bg-popover p-3.5 text-popover-foreground shadow-xl outline-none origin-(--transform-origin) transition-[opacity,scale] duration-120 data-starting-style:scale-96 data-starting-style:opacity-0 data-ending-style:scale-96 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkMenuContentClass =
  "z-50 min-w-52 max-h-(--available-height) overflow-y-auto rounded-xl border border-border bg-popover p-1 text-popover-foreground shadow-xl outline-none origin-(--transform-origin) transition-[opacity,scale] duration-120 data-starting-style:scale-96 data-starting-style:opacity-0 data-ending-style:scale-96 data-ending-style:opacity-0 motion-reduce:transition-none";

export const sdkMenuItemClass =
  "flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-xs text-popover-foreground no-underline outline-none select-none cursor-pointer data-highlighted:bg-accent data-highlighted:text-accent-foreground data-disabled:pointer-events-none data-disabled:opacity-50";

export const sdkMenuSeparatorClass = "my-1 h-px bg-border/80";

export const sdkDrawerBackdropClass =
  "fixed inset-0 bg-black/45 backdrop-blur-[1px]";

export const sdkDrawerContentLeftClass =
  "flex h-dvh w-72 max-w-[85vw] flex-col border-r border-border bg-sidebar text-sidebar-foreground shadow-2xl outline-none";

export const sdkDrawerContentRightClass =
  "flex h-dvh w-[min(46rem,94vw)] flex-col border-l border-border bg-card text-card-foreground shadow-2xl outline-none";

export const sdkSwitchClass = cn(
  "inline-flex h-4 w-7 shrink-0 items-center rounded-full border border-input bg-muted p-px transition-colors cursor-pointer",
  "data-checked:border-primary data-checked:bg-primary data-disabled:cursor-not-allowed data-disabled:opacity-50",
  focusRing,
);

export const sdkSwitchThumbClass =
  "block size-3 rounded-full bg-background shadow-xs transition-transform data-checked:translate-x-3";

export const sdkCheckboxClass = cn(
  "inline-flex size-4 shrink-0 items-center justify-center rounded border border-input bg-field text-primary-foreground shadow-2xs transition-colors cursor-pointer",
  "hover:border-primary/70 data-checked:border-primary data-checked:bg-primary data-disabled:cursor-not-allowed data-disabled:opacity-50",
  focusRing,
);

export const sdkCardClass = "rounded-xl border border-border bg-card text-card-foreground shadow-xs";

export const sdkTableFrameClass = "scroll-thin relative overflow-x-auto rounded-xl border border-border bg-card";

export const sdkTableClass = "w-full border-collapse text-sm";

export const sdkTableHeadCellClass =
  "h-10 px-3 text-left align-middle text-xs font-medium whitespace-nowrap text-muted-foreground";

export const sdkTableCellClass = "border-t border-border/70 px-3 py-2.5 align-middle";
