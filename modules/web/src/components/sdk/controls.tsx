import type { FormEvent, KeyboardEvent, ReactNode, Ref } from "react";
import { useMemo, useState } from "react";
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
import {
  Dialog,
  DialogBackdrop,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogTitle,
  DialogTrigger,
} from "@ui-sdk/react/dialog";
import { Field, FieldDescription, FieldError, FieldLabel } from "@ui-sdk/react/field";
import { Input, InputClear, InputGroup } from "@ui-sdk/react/input";
import { PasswordInput, PasswordInputControl, PasswordInputToggle } from "@ui-sdk/react/password-input";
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
  ArrowDown,
  ArrowUp,
  ArrowUpDown,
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
  Eye,
  EyeOff,
  Search,
  X,
  type LucideIcon,
} from "lucide-react";

import { isLoginRedirectPending, UnauthorizedError } from "@/lib/api";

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
  sdkTableCellClass,
  sdkTableClass,
  sdkTableFrameClass,
  sdkTableHeadCellClass,
  sdkTooltipContentClass,
} from "@/components/sdk/styles";
import { EmptyState } from "@/components/console/EmptyState";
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
  className,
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
      className={cn(sdkSegmentedClass, className)}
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
  showLabel,
  description,
  error,
  required,
  fieldClassName,
  className,
  itemClassName,
  disabled,
  placeholder,
}: {
  label: string;
  options: SelectOption<T>[];
  // An empty value shows `placeholder` until the user picks an option.
  value: T | "";
  onValueChange: (value: T) => void;
  icon?: LucideIcon;
  showLabel?: boolean;
  description?: ReactNode;
  error?: string;
  required?: boolean;
  fieldClassName?: string;
  className?: string;
  itemClassName?: string;
  disabled?: boolean;
  placeholder?: string;
}) {
  const hasFieldLayout = Boolean(showLabel || description || error || required);

  return (
    <Field
      invalid={error ? true : undefined}
      className={cn(hasFieldLayout ? "flex flex-col gap-1.5" : "contents", fieldClassName)}
    >
      {showLabel && <FieldLabel className="text-sm font-medium">{label}</FieldLabel>}
      <Select
        items={options}
        value={value === "" ? null : value}
        placeholder={placeholder}
        disabled={disabled}
        required={required}
        onValueChange={(next) => {
          if (next) onValueChange(next);
        }}
      >
        <SelectTrigger
          aria-label={showLabel ? undefined : label}
          aria-required={required || undefined}
          className={cn(sdkSelectTriggerClass, className)}
        >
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
      {description && <FieldDescription className="text-xs text-muted-foreground">{description}</FieldDescription>}
      {error && (
        <FieldError match className="text-xs text-destructive">
          {error}
        </FieldError>
      )}
    </Field>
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
  stepOnly = false,
}: {
  label: string;
  jumpLabel: string;
  noun: string;
  totalItems: number;
  page: number;
  pageCount: number;
  pageSize: number;
  onPageChange: (page: number) => void;
  // Previous and Next alone, for a list that can only be read in order.
  stepOnly?: boolean;
}) {
  if (pageCount <= 1) return null;

  const first = totalItems === 0 ? 0 : (page - 1) * pageSize + 1;
  const last = Math.min(page * pageSize, totalItems);
  const pages = Array.from({ length: pageCount }, (_, i) => {
    const val = String(i + 1);
    return { value: val, label: val };
  });

  const summary = `Showing ${first.toLocaleString()}–${last.toLocaleString()} of ${totalItems.toLocaleString()} ${noun}`;
  if (stepOnly) {
    return (
      <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
        <p className="text-xs text-muted-foreground tabular-nums">{summary}</p>
        <div role="group" aria-label={label} className="flex items-center gap-2">
          <Button
            className={sdkButtonClass("outline", "xs", "gap-1 px-2")}
            disabled={page <= 1}
            aria-label={`Previous ${noun} page`}
            onClick={() => onPageChange(page - 1)}
          >
            <ChevronLeft className="size-3.5" aria-hidden="true" />
            <span>Previous</span>
          </Button>
          <Button
            className={sdkButtonClass("outline", "xs", "gap-1 px-2")}
            disabled={page >= pageCount}
            aria-label={`Next ${noun} page`}
            onClick={() => onPageChange(page + 1)}
          >
            <span>Next</span>
            <ChevronRight className="size-3.5" aria-hidden="true" />
          </Button>
        </div>
      </div>
    );
  }

  return (
    <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
      <p className="text-xs text-muted-foreground tabular-nums">{summary}</p>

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
  hideLabel,
  className,
}: {
  label: string;
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  disabled?: boolean;
  // For table cells, where the column header already says what the switch does.
  hideLabel?: boolean;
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
      <FieldLabel
        className={hideLabel ? "sr-only" : "cursor-pointer select-none text-xs font-medium text-muted-foreground"}
      >
        {label}
      </FieldLabel>
    </Field>
  );
}

export interface SdkColumn<T> {
  id: string;
  header: string;
  // Visually hidden header, for action columns.
  hideHeader?: boolean;
  cell: (row: T) => ReactNode;
  sortValue?: (row: T) => string | number | null;
  className?: string;
}

export type SdkSort = { column: string; direction: "ascending" | "descending" } | null;

export function sortRows<T>(rows: T[], columns: SdkColumn<T>[], sort: SdkSort): T[] {
  const value = sort && columns.find((column) => column.id === sort.column)?.sortValue;
  if (!sort || !value) return rows;
  const sign = sort.direction === "ascending" ? 1 : -1;
  return [...rows].sort((a, b) => {
    const left = value(a);
    const right = value(b);
    // Rows without a value sort last in either direction.
    if (left === null || right === null) return left === right ? 0 : left === null ? 1 : -1;
    if (left < right) return -sign;
    if (left > right) return sign;
    return 0;
  });
}

export function nextSort(current: SdkSort, column: string): SdkSort {
  if (current?.column !== column) return { column, direction: "ascending" };
  return current.direction === "ascending" ? { column, direction: "descending" } : null;
}

export function SdkDataTable<T>({
  label,
  noun,
  rows,
  rowKey,
  columns,
  emptyTitle,
  emptyDescription,
  filter,
  pageSize = 50,
  serverPaging,
  sortScope,
}: {
  label: string;
  noun: string;
  // Names sort buttons "Sort <scope> by <header>" when a page has two tables.
  sortScope?: string;
  rows: T[];
  rowKey: (row: T) => string;
  columns: SdkColumn<T>[];
  emptyTitle: string;
  emptyDescription: string;
  // `matches` receives the trimmed, lower-cased query.
  filter?: { label: string; placeholder?: string; matches: (row: T, query: string) => boolean };
  pageSize?: number;
  serverPaging?: {
    page: number;
    pageCount: number;
    pageSize: number;
    totalItems: number;
    onPageChange: (page: number) => void;
    stepOnly?: boolean;
  };
}) {
  const [sort, setSort] = useState<SdkSort>(null);
  const [query, setQuery] = useState("");
  const [clientPage, setClientPage] = useState(1);

  const visible = useMemo(() => {
    const needle = query.trim().toLowerCase();
    const filtered = filter && needle ? rows.filter((row) => filter.matches(row, needle)) : rows;
    return sortRows(filtered, columns, sort);
  }, [rows, columns, sort, query, filter]);

  const clientPageCount = Math.max(1, Math.ceil(visible.length / pageSize));
  const page = serverPaging ? serverPaging.page : Math.min(clientPage, clientPageCount);
  const pageRows = serverPaging ? visible : visible.slice((page - 1) * pageSize, page * pageSize);

  return (
    <div className="flex flex-col gap-3">
      {filter && (
        <SdkSearchField
          label={filter.label}
          clearLabel={`Clear ${filter.label.toLowerCase()}`}
          value={query}
          onValueChange={(value) => {
            setQuery(value);
            setClientPage(1);
          }}
          placeholder={filter.placeholder}
          className="w-full sm:max-w-sm"
        />
      )}
      <div className={sdkTableFrameClass}>
        <table aria-label={label} className={sdkTableClass}>
          <thead>
            <tr>
              {columns.map((column) => {
                const direction = sort?.column === column.id ? sort.direction : undefined;
                const SortIcon = direction === "ascending" ? ArrowUp : direction === "descending" ? ArrowDown : ArrowUpDown;
                return (
                  <th
                    key={column.id}
                    scope="col"
                    aria-sort={column.sortValue ? (direction ?? "none") : undefined}
                    className={cn(sdkTableHeadCellClass, column.className)}
                  >
                    {column.hideHeader ? (
                      <span className="sr-only">{column.header}</span>
                    ) : column.sortValue ? (
                      <Button
                        aria-label={sortScope ? `Sort ${sortScope} by ${column.header}` : `Sort by ${column.header}`}
                        onClick={() => setSort((current) => nextSort(current, column.id))}
                        className={sdkButtonClass("ghost", "xs", "-ml-2 gap-1 text-xs font-medium text-muted-foreground")}
                      >
                        {column.header}
                        <SortIcon className="size-3" aria-hidden="true" />
                      </Button>
                    ) : (
                      column.header
                    )}
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {pageRows.length > 0 ? (
              pageRows.map((row) => (
                <tr key={rowKey(row)}>
                  {columns.map((column) => (
                    <td key={column.id} className={cn(sdkTableCellClass, column.className)}>
                      {column.cell(row)}
                    </td>
                  ))}
                </tr>
              ))
            ) : (
              <tr>
                <td colSpan={columns.length} className={sdkTableCellClass}>
                  <EmptyState title={emptyTitle} description={emptyDescription} className="min-h-48 border-0" />
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>
      <SdkPagination
        label={`${label} pages`}
        jumpLabel={`Jump to ${noun} page`}
        noun={noun}
        totalItems={serverPaging ? serverPaging.totalItems : visible.length}
        page={page}
        pageCount={serverPaging ? serverPaging.pageCount : clientPageCount}
        pageSize={serverPaging ? serverPaging.pageSize : pageSize}
        onPageChange={serverPaging ? serverPaging.onPageChange : setClientPage}
        stepOnly={serverPaging?.stepOnly}
      />
    </div>
  );
}

// Validation lives in app code: pass `error` to mark the field invalid and show the message.
export function SdkTextField({
  label,
  value,
  onValueChange,
  description,
  error,
  required,
  placeholder,
  autoComplete = "off",
  className,
  inputClassName,
}: {
  label: string;
  value: string;
  onValueChange: (value: string) => void;
  description?: ReactNode;
  error?: string;
  required?: boolean;
  placeholder?: string;
  autoComplete?: string;
  className?: string;
  inputClassName?: string;
}) {
  return (
    <Field invalid={error ? true : undefined} className={cn("flex flex-col gap-1.5", className)}>
      <FieldLabel className="text-sm font-medium">{label}</FieldLabel>
      <Input
        value={value}
        onValueChange={onValueChange}
        aria-required={required || undefined}
        placeholder={placeholder}
        autoComplete={autoComplete}
        className={cn(sdkStandaloneInputClass, inputClassName)}
      />
      {description && <FieldDescription className="text-xs text-muted-foreground">{description}</FieldDescription>}
      {error && (
        <FieldError match className="text-xs text-destructive">
          {error}
        </FieldError>
      )}
    </Field>
  );
}

// Secret entry: PasswordInput keeps the value out of agent snapshots.
export function SdkPasswordField({
  label,
  value,
  onValueChange,
  description,
  error,
  required,
  placeholder,
  autoComplete = "new-password",
}: {
  label: string;
  value: string;
  onValueChange: (value: string) => void;
  description?: ReactNode;
  error?: string;
  required?: boolean;
  placeholder?: string;
  autoComplete?: string;
}) {
  return (
    <Field invalid={error ? true : undefined} className="flex flex-col gap-1.5">
      <FieldLabel className="text-sm font-medium">{label}</FieldLabel>
      <PasswordInput
        value={value}
        onValueChange={onValueChange}
        autoComplete={autoComplete}
        className={cn(sdkInputGroupClass, "h-9 text-sm has-[[aria-invalid=true]]:border-destructive")}
      >
        <PasswordInputControl
          aria-required={required || undefined}
          placeholder={placeholder}
          className="w-full min-w-0 bg-transparent text-sm text-foreground outline-none placeholder:text-muted-foreground"
        />
        <PasswordInputToggle
          aria-label={`Show ${label.toLowerCase()}`}
          className={cn(
            "inline-flex size-6 items-center justify-center rounded text-muted-foreground hover:text-foreground cursor-pointer",
            focusRing,
          )}
        >
          {(state) =>
            state.visible ? <EyeOff className="size-4" aria-hidden="true" /> : <Eye className="size-4" aria-hidden="true" />
          }
        </PasswordInputToggle>
      </PasswordInput>
      {description && <FieldDescription className="text-xs text-muted-foreground">{description}</FieldDescription>}
      {error && (
        <FieldError match className="text-xs text-destructive">
          {error}
        </FieldError>
      )}
    </Field>
  );
}

// `onSubmit` closes the dialog when it resolves to anything but `false`; a rejection keeps it open.
export function SdkFormDialog({
  trigger,
  triggerLabel,
  triggerClassName,
  triggerDisabled,
  triggerRef,
  title,
  description,
  submitLabel,
  pending,
  onSubmit,
  onOpenChange,
  children,
}: {
  trigger: ReactNode;
  triggerLabel?: string;
  triggerClassName?: string;
  triggerDisabled?: boolean;
  triggerRef?: Ref<HTMLButtonElement>;
  title: string;
  description?: ReactNode;
  submitLabel: string;
  pending?: boolean;
  onSubmit: () => Promise<boolean | void> | boolean | void;
  onOpenChange?: (open: boolean) => void;
  children: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  function change(next: boolean) {
    setOpen(next);
    onOpenChange?.(next);
  }
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    try {
      if ((await onSubmit()) !== false) change(false);
    } catch {
      // The caller reports the failure; the dialog stays open so the input is kept.
    }
  }
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogTrigger ref={triggerRef} disabled={triggerDisabled} aria-label={triggerLabel} className={triggerClassName ?? sdkButtonClass("primary", "md")}>
        {trigger}
      </DialogTrigger>
      <DialogBackdrop className={sdkDialogBackdropClass} />
      <DialogContent className={sdkDialogContentClass}>
        <DialogTitle className="text-lg font-semibold">{title}</DialogTitle>
        {description && (
          <DialogDescription className="mt-1 text-sm text-muted-foreground">{description}</DialogDescription>
        )}
        <form noValidate className="mt-4 flex flex-col gap-4" onSubmit={(event) => void submit(event)}>
          {children}
          {/* Sticky so the actions stay reachable when a long form scrolls inside the dialog. */}
          <div className="sticky -bottom-5 -mx-5 -mb-5 flex flex-wrap justify-end gap-2 bg-card px-5 pt-1 pb-5">
            <DialogClose className={sdkButtonClass("outline", "md")}>Cancel</DialogClose>
            <Button type="submit" disabled={pending} className={sdkButtonClass("primary", "md")}>
              {submitLabel}
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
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
  if (error instanceof UnauthorizedError && isLoginRedirectPending()) {
    return null;
  }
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
  triggerLabel,
  triggerClassName,
  triggerDisabled,
  title,
  description,
  confirmLabel,
  agentConfirmation,
  pendingAnnouncement,
  pending,
  requireText,
  children,
  confirmDisabled,
  onOpenChange,
  onConfirm,
}: {
  trigger: ReactNode;
  triggerLabel?: string;
  triggerClassName?: string;
  triggerDisabled?: boolean;
  title: string;
  description: string;
  confirmLabel: string;
  agentConfirmation: string;
  pendingAnnouncement?: string;
  pending?: boolean;
  requireText?: { label: string; value: string; hint: ReactNode };
  /** Shown between the description and the buttons, such as what the action changes. */
  children?: ReactNode;
  confirmDisabled?: boolean;
  onOpenChange?: (open: boolean) => void;
  onConfirm: () => Promise<unknown> | void;
}) {
  const [typed, setTyped] = useState("");
  return (
    <AlertDialog
      onOpenChange={(open) => {
        if (!open) setTyped("");
        onOpenChange?.(open);
      }}
      pendingAnnouncement={pendingAnnouncement}
    >
      <AlertDialogTrigger
        disabled={triggerDisabled}
        aria-label={triggerLabel}
        className={triggerClassName ?? sdkButtonClass("outline", "sm", "text-destructive")}
      >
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
        {children}
        <div className="mt-5 flex flex-wrap justify-end gap-2">
          <AlertDialogClose className={sdkButtonClass("outline")}>Cancel</AlertDialogClose>
          <AlertDialogClose
            value="confirm"
            action={onConfirm}
            disabled={
              pending || confirmDisabled || (requireText !== undefined && typed !== requireText.value)
            }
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
