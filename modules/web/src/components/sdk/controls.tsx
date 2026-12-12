import type { KeyboardEvent, ReactNode } from "react";
import { useState } from "react";
import { formatDistanceToNow } from "date-fns";
import {
  AlertDialog,
  AlertDialogBackdrop,
  AlertDialogClose,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "@ui-sdk/react/alert-dialog";
import { Button } from "@ui-sdk/react/button";
import { Checkbox, CheckboxIndicator } from "@ui-sdk/react/checkbox";
import { Field, FieldDescription, FieldLabel } from "@ui-sdk/react/field";
import { Input, InputClear, InputGroup } from "@ui-sdk/react/input";
import { Switch, SwitchThumb } from "@ui-sdk/react/switch";
import {
  Pagination,
  PaginationEllipsis,
  PaginationItem,
  PaginationLink,
  PaginationList,
  PaginationNext,
  PaginationPrevious,
} from "@ui-sdk/react/pagination";
import {
  SegmentedControl,
  SegmentedControlIndicator,
  SegmentedControlItem,
} from "@ui-sdk/react/segmented-control";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectItemIndicator,
  SelectTrigger,
  SelectValue,
} from "@ui-sdk/react/select";
import { Toast, ToastDescription, ToastRegion, ToastTitle, toast, type ToastData } from "@ui-sdk/react/toast";
import { Tooltip, TooltipContent, TooltipTrigger } from "@ui-sdk/react/tooltip";
import {
  Check,
  CircleCheck,
  CircleX,
  Info,
  TriangleAlert,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Copy,
  Ellipsis,
  Search,
  X,
  type LucideIcon,
} from "lucide-react";

import {
  focusRing,
  sdkButtonClass,
  sdkCheckboxClass,
  sdkDialogBackdropClass,
  sdkDialogContentClass,
  sdkInputClass,
  sdkInputGroupClass,
  sdkSegmentedClass,
  sdkSegmentedIndicatorClass,
  sdkSegmentedItemClass,
  sdkSelectContentClass,
  sdkSelectItemClass,
  sdkSelectTriggerClass,
  sdkStandaloneInputClass,
  sdkSwitchClass,
  sdkSwitchThumbClass,
  sdkTooltipContentClass,
} from "@/components/sdk/styles";
import { cn } from "@/lib/utils";

export function SdkSearchField({
  label,
  clearLabel,
  value,
  onValueChange,
  placeholder,
  onKeyDown,
  icon: Icon = Search,
  className,
  inputClassName,
}: {
  label: string;
  clearLabel: string;
  value: string;
  onValueChange: (value: string) => void;
  placeholder?: string;
  onKeyDown?: (event: KeyboardEvent<HTMLInputElement>) => void;
  icon?: LucideIcon;
  className?: string;
  inputClassName?: string;
}) {
  return (
    <InputGroup className={cn(sdkInputGroupClass, className)}>
      <Icon className="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
      <Input
        type="search"
        aria-label={label}
        placeholder={placeholder}
        value={value}
        onValueChange={onValueChange}
        onKeyDown={onKeyDown}
        className={cn(sdkInputClass, inputClassName)}
      />
      <InputClear
        aria-label={clearLabel}
        className={cn(
          "inline-flex size-5 items-center justify-center rounded text-muted-foreground hover:bg-muted hover:text-foreground cursor-pointer",
          focusRing,
        )}
      >
        <X className="size-3" aria-hidden="true" />
      </InputClear>
    </InputGroup>
  );
}

export interface SegmentedOption<T extends string> {
  value: T;
  label: ReactNode;
}

export function SdkSegmentedTabs<T extends string>({
  label,
  options,
  value,
  onValueChange,
  className = sdkSegmentedClass,
  indicatorClassName = sdkSegmentedIndicatorClass,
  itemClassName = sdkSegmentedItemClass,
}: {
  label: string;
  options: SegmentedOption<T>[];
  value: T;
  onValueChange: (value: T) => void;
  className?: string;
  indicatorClassName?: string;
  itemClassName?: string;
}) {
  return (
    <SegmentedControl
      aria-label={label}
      value={value}
      onValueChange={(next) => {
        if (next) onValueChange(next);
      }}
      className={className}
    >
      <SegmentedControlIndicator className={indicatorClassName} />
      {options.map((option) => (
        <SegmentedControlItem
          key={option.value}
          value={option.value}
          className={itemClassName}
        >
          {option.label}
        </SegmentedControlItem>
      ))}
    </SegmentedControl>
  );
}

export interface SelectOption<T extends string> {
  value: T;
  label: string;
}

export function SdkOptionSelect<T extends string>({
  label,
  options,
  value,
  onValueChange,
  icon: Icon,
  className,
  itemClassName,
  disabled,
}: {
  label: string;
  options: SelectOption<T>[];
  value: T;
  onValueChange: (value: T) => void;
  icon?: LucideIcon;
  className?: string;
  itemClassName?: string;
  disabled?: boolean;
}) {
  return (
    <Select
      items={options}
      value={value}
      disabled={disabled}
      onValueChange={(next) => {
        if (next) onValueChange(next);
      }}
    >
      <SelectTrigger aria-label={label} className={cn(sdkSelectTriggerClass, className)}>
        {Icon ? (
          <span className="flex min-w-0 items-center gap-1.5 truncate">
            <Icon className="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
            <SelectValue />
          </span>
        ) : (
          <SelectValue />
        )}
        <ChevronDown className="size-3.5 shrink-0 text-muted-foreground" aria-hidden="true" />
      </SelectTrigger>
      <SelectContent sideOffset={4} className={sdkSelectContentClass}>
        {options.map((option) => (
          <SelectItem
            key={option.value}
            value={option.value}
            className={cn(sdkSelectItemClass, itemClassName)}
          >
            <span className="truncate">{option.label}</span>
            <SelectItemIndicator>
              <Check className="size-3.5 shrink-0" aria-hidden="true" />
            </SelectItemIndicator>
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}

const pageLinkClass = cn(
  "inline-flex h-7 min-w-7 items-center justify-center rounded-md px-2 font-mono text-xs transition-colors cursor-pointer",
  "text-muted-foreground hover:bg-accent hover:text-foreground",
  "data-current:bg-primary data-current:text-primary-foreground data-current:font-semibold",
  focusRing,
);

export function SdkPagination({
  label,
  jumpLabel,
  noun,
  totalItems,
  page,
  pageCount,
  pageSize,
  onPageChange,
}: {
  label: string;
  jumpLabel: string;
  noun: string;
  totalItems: number;
  page: number;
  pageCount: number;
  pageSize: number;
  onPageChange: (page: number) => void;
}) {
  if (pageCount <= 1) return null;

  const first = totalItems === 0 ? 0 : (page - 1) * pageSize + 1;
  const last = Math.min(page * pageSize, totalItems);
  const pages = Array.from({ length: pageCount }, (_, i) => {
    const val = String(i + 1);
    return { value: val, label: val };
  });

  return (
    <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
      <p className="text-xs text-muted-foreground tabular-nums">
        {`Showing ${first.toLocaleString()}–${last.toLocaleString()} of ${totalItems.toLocaleString()} ${noun}`}
      </p>

      <Pagination aria-label={label} pageCount={pageCount} page={page} onPageChange={onPageChange}>
        <PaginationList className="flex items-center gap-1">
          {({ items }) => (
            <>
              <PaginationItem>
                <PaginationPrevious className={sdkButtonClass("outline", "xs", "gap-1 px-2")}>
                  <ChevronLeft className="size-3.5" aria-hidden="true" />
                  <span>Previous</span>
                </PaginationPrevious>
              </PaginationItem>

              {items.map((item) => (
                <PaginationItem key={item}>
                  {typeof item === "number" ? (
                    <PaginationLink page={item} className={pageLinkClass} />
                  ) : (
                    <PaginationEllipsis className="inline-flex h-7 w-7 items-center justify-center text-muted-foreground">
                      <Ellipsis className="size-3.5" aria-hidden="true" />
                    </PaginationEllipsis>
                  )}
                </PaginationItem>
              ))}

              <PaginationItem>
                <PaginationNext className={sdkButtonClass("outline", "xs", "gap-1 px-2")}>
                  <span>Next</span>
                  <ChevronRight className="size-3.5" aria-hidden="true" />
                </PaginationNext>
              </PaginationItem>
            </>
          )}
        </PaginationList>
      </Pagination>

      <div className="flex items-center gap-2 text-xs text-muted-foreground">
        <span>Page</span>
        <Select
          items={pages}
          value={String(page)}
          onValueChange={(next) => {
            if (next) onPageChange(Number(next));
          }}
        >
          <SelectTrigger aria-label={jumpLabel} className={cn(sdkSelectTriggerClass, "h-7 w-20 font-mono")}>
            <SelectValue />
            <ChevronDown className="size-3 shrink-0" aria-hidden="true" />
          </SelectTrigger>
          <SelectContent sideOffset={4} className={sdkSelectContentClass}>
            {pages.map((p) => (
              <SelectItem key={p.value} value={p.value} className={cn(sdkSelectItemClass, "font-mono")}>
                {p.label}
                <SelectItemIndicator>
                  <Check className="size-3 shrink-0" aria-hidden="true" />
                </SelectItemIndicator>
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
      </div>
    </div>
  );
}

export function SdkTimestamp({
  value,
  className,
}: {
  value: string | Date;
  className?: string;
}) {
  const date = value instanceof Date ? value : new Date(value);
  const iso = Number.isNaN(date.getTime()) ? String(value) : date.toISOString();
  const relative = Number.isNaN(date.getTime())
    ? String(value)
    : formatDistanceToNow(date, { addSuffix: true });

  return (
    <time
      dateTime={iso}
      title={iso}
      className={cn("tabular-nums text-muted-foreground", className)}
    >
      {relative}
    </time>
  );
}

export function SdkCopyButton({
  value,
  label,
  toastMessage = "Copied",
  className,
}: {
  value: string;
  label: string;
  toastMessage?: string;
  className?: string;
}) {
  const [copied, setCopied] = useState(false);

  async function handleCopy() {
    try {
      await navigator.clipboard.writeText(value);
    } catch {
      toast.error("Could not copy to clipboard");
      return;
    }
    setCopied(true);
    toast.success(toastMessage);
    window.setTimeout(() => setCopied(false), 1200);
  }

  return (
    <Button
      aria-label={label}
      onClick={() => void handleCopy()}
      className={sdkButtonClass("ghost", "icon", className)}
    >
      {copied ? (
        <Check className="size-3.5 text-success" aria-hidden="true" />
      ) : (
        <Copy className="size-3.5" aria-hidden="true" />
      )}
    </Button>
  );
}

export function SdkInfoTooltip({
  label,
  content,
  children,
  side = "top",
}: {
  label: string;
  content: ReactNode;
  children: ReactNode;
  side?: "top" | "bottom" | "left" | "right";
}) {
  return (
    <Tooltip>
      <TooltipTrigger
        aria-label={label}
        render={<span tabIndex={0} className={cn("inline-flex items-center rounded", focusRing)} />}
      >
        {children}
      </TooltipTrigger>
      <TooltipContent side={side} sideOffset={6} className={sdkTooltipContentClass}>
        {content}
      </TooltipContent>
    </Tooltip>
  );
}

export type ToneVariant =
  | "success"
  | "warning"
  | "destructive"
  | "replace"
  | "info"
  | "primary"
  | "secondary"
  | "outline"
  | "muted";

const toneStyles: Record<ToneVariant, string> = {
  success: "border-success/30 bg-success/12 text-success",
  warning: "border-warning/35 bg-warning/12 text-warning",
  destructive: "border-destructive/35 bg-destructive/12 text-destructive",
  replace: "border-replace/30 bg-replace/12 text-replace",
  info: "border-info/30 bg-info/12 text-info",
  primary: "border-primary/30 bg-primary/12 text-primary",
  secondary: "border-border/80 bg-secondary text-secondary-foreground",
  outline: "border-border bg-transparent text-muted-foreground",
  muted: "border-border/60 bg-muted text-muted-foreground",
};

export function SdkToneBadge({
  tone = "secondary",
  className,
  children,
}: {
  tone?: ToneVariant;
  className?: string;
  children: ReactNode;
}) {
  return (
    <span
      className={cn(
        "inline-flex shrink-0 items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium leading-4 whitespace-nowrap",
        toneStyles[tone],
        className,
      )}
    >
      {children}
    </span>
  );
}

export function SdkStatusPill({ status }: { status: string }) {
  if (status === "succeeded") {
    return (
      <SdkToneBadge tone="success">
        <span className="size-1.5 rounded-full bg-current" aria-hidden="true" />
        succeeded
      </SdkToneBadge>
    );
  }
  if (status === "failed") {
    return (
      <SdkToneBadge tone="destructive">
        <span className="size-1.5 rounded-full bg-current" aria-hidden="true" />
        failed
      </SdkToneBadge>
    );
  }
  if (status === "in-progress") {
    return (
      <SdkToneBadge tone="info">
        <span className="size-1.5 rounded-full bg-current animate-pulse" aria-hidden="true" />
        in progress
      </SdkToneBadge>
    );
  }
  if (status === "cancelled") {
    return <SdkToneBadge tone="muted">cancelled</SdkToneBadge>;
  }
  return <SdkToneBadge tone="outline">{status}</SdkToneBadge>;
}

export function SdkCheckbox({
  label,
  checked,
  onCheckedChange,
  count,
  disabled,
  className,
}: {
  label: string;
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  count?: number;
  disabled?: boolean;
  className?: string;
}) {
  return (
    <Field className={cn("inline-flex flex-row items-center gap-2", className)}>
      <Checkbox
        checked={checked}
        disabled={disabled}
        onCheckedChange={(next) => onCheckedChange(next === true)}
        className={sdkCheckboxClass}
      >
        <CheckboxIndicator className="flex items-center justify-center">
          <Check className="size-3" strokeWidth={2.5} aria-hidden="true" />
        </CheckboxIndicator>
      </Checkbox>
      <FieldLabel className="cursor-pointer select-none text-xs font-medium text-foreground">
        {label}
      </FieldLabel>
      {count !== undefined && (
        <span
          aria-hidden="true"
          className="rounded bg-muted px-1.5 py-0.5 font-mono text-[11px] leading-none tabular-nums text-muted-foreground"
        >
          {count.toLocaleString()}
        </span>
      )}
    </Field>
  );
}

export function SdkSwitch({
  label,
  checked,
  onCheckedChange,
  disabled,
  className,
}: {
  label: string;
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  disabled?: boolean;
  className?: string;
}) {
  return (
    <Field className={cn("inline-flex flex-row items-center gap-2", className)}>
      <Switch
        checked={checked}
        disabled={disabled}
        onCheckedChange={(next) => onCheckedChange(next === true)}
        className={sdkSwitchClass}
      >
        <SwitchThumb className={sdkSwitchThumbClass} />
      </Switch>
      <FieldLabel className="cursor-pointer select-none text-xs font-medium text-muted-foreground">
        {label}
      </FieldLabel>
    </Field>
  );
}

export function SdkLoadError({
  title,
  error,
  onRetry,
  retryLabel = "Retry",
}: {
  title: string;
  error: unknown;
  onRetry: () => void;
  retryLabel?: string;
}) {
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-destructive/40 bg-card p-4">
      <div role="alert">
        <p className="text-sm font-semibold text-destructive">{title}</p>
        {error instanceof Error && (
          <p className="mt-1 text-sm text-muted-foreground">{error.message}</p>
        )}
      </div>
      <Button onClick={onRetry} className={sdkButtonClass("outline")}>
        {retryLabel}
      </Button>
    </div>
  );
}

export type SdkCalloutTone = "info" | "warning" | "destructive";

const calloutTones: Record<SdkCalloutTone, { icon: LucideIcon; iconClass: string; frame: string; title: string }> = {
  info: { icon: Info, iconClass: "text-primary", frame: "border-border bg-card", title: "text-foreground" },
  warning: { icon: TriangleAlert, iconClass: "text-warning", frame: "border-warning/50 bg-warning/10", title: "text-foreground" },
  destructive: { icon: CircleX, iconClass: "text-destructive", frame: "border-destructive/40 bg-card", title: "text-destructive" },
};

// Destructive callouts report a failure, so they announce; other tones are static notices.
export function SdkCallout({
  tone = "info",
  title,
  children,
}: {
  tone?: SdkCalloutTone;
  title: string;
  children?: ReactNode;
}) {
  const { icon: Icon, iconClass, frame, title: titleClass } = calloutTones[tone];
  return (
    <div
      role={tone === "destructive" ? "alert" : undefined}
      className={cn("flex gap-3 rounded-lg border p-4 text-sm", frame)}
    >
      <Icon className={cn("mt-0.5 size-4 shrink-0", iconClass)} aria-hidden="true" />
      <div className="flex min-w-0 flex-col gap-1">
        <p className={cn("font-semibold", titleClass)}>{title}</p>
        {children && <div className="text-muted-foreground">{children}</div>}
      </div>
    </div>
  );
}

export function SdkSkeleton({ className }: { className?: string }) {
  return <div aria-hidden="true" className={cn("animate-pulse rounded-md bg-muted", className)} />;
}

// Each trigger owns its dialog so data-agent-confirm is readable while the dialog is closed.
export function SdkConfirmDialog({
  trigger,
  triggerDisabled,
  title,
  description,
  confirmLabel,
  agentConfirmation,
  pendingAnnouncement,
  pending,
  requireText,
  onConfirm,
}: {
  trigger: ReactNode;
  triggerDisabled?: boolean;
  title: string;
  description: string;
  confirmLabel: string;
  agentConfirmation: string;
  pendingAnnouncement?: string;
  pending?: boolean;
  requireText?: { label: string; value: string; hint: ReactNode };
  onConfirm: () => Promise<unknown> | void;
}) {
  const [typed, setTyped] = useState("");
  return (
    <AlertDialog
      onOpenChange={(open) => { if (!open) setTyped(""); }}
      pendingAnnouncement={pendingAnnouncement}
    >
      <AlertDialogTrigger disabled={triggerDisabled} className={sdkButtonClass("outline", "sm", "text-destructive")}>
        {trigger}
      </AlertDialogTrigger>
      <AlertDialogBackdrop className={sdkDialogBackdropClass} />
      <AlertDialogContent className={sdkDialogContentClass}>
        <AlertDialogTitle className="text-lg font-semibold">{title}</AlertDialogTitle>
        <AlertDialogDescription className="mt-1 text-sm text-muted-foreground">{description}</AlertDialogDescription>
        {requireText && (
          <Field className="mt-4 grid gap-1.5">
            <FieldLabel className="text-xs font-medium">{requireText.label}</FieldLabel>
            <Input value={typed} onValueChange={setTyped} autoComplete="off" className={cn(sdkStandaloneInputClass, "font-mono")} />
            <FieldDescription className="text-xs text-muted-foreground">{requireText.hint}</FieldDescription>
          </Field>
        )}
        <div className="mt-5 flex flex-wrap justify-end gap-2">
          <AlertDialogClose className={sdkButtonClass("outline")}>Cancel</AlertDialogClose>
          <AlertDialogClose
            value="confirm"
            action={onConfirm}
            disabled={pending || (requireText !== undefined && typed !== requireText.value)}
            data-agent-confirm={agentConfirmation}
            className={sdkButtonClass("destructive")}
          >
            {confirmLabel}
          </AlertDialogClose>
        </div>
      </AlertDialogContent>
    </AlertDialog>
  );
}

const toastIcons: Partial<Record<ToastData["type"], { icon: LucideIcon; className: string }>> = {
  success: { icon: CircleCheck, className: "text-success" },
  error: { icon: CircleX, className: "text-destructive" },
  warning: { icon: TriangleAlert, className: "text-warning" },
  info: { icon: Info, className: "text-primary" },
};

// Mounted once at the app root; show toasts with `toast` from @ui-sdk/react/toast.
export function SdkToaster() {
  return (
    <ToastRegion side="bottom" align="end">
      {(data) => {
        const tone = toastIcons[data.type];
        return (
          <Toast className="flex items-start gap-2.5 rounded-lg border border-border bg-popover p-3 pr-4 text-sm text-popover-foreground shadow-lg">
            {tone && <tone.icon size={16} aria-hidden="true" className={cn("mt-0.5 shrink-0", tone.className)} />}
            <div className="grid min-w-0 gap-0.5">
              <ToastTitle className="font-medium wrap-anywhere" />
              <ToastDescription className="text-xs text-muted-foreground wrap-anywhere" />
            </div>
          </Toast>
        );
      }}
    </ToastRegion>
  );
}
