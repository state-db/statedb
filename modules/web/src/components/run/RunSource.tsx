import { Button } from "@ui-sdk/react/button";
import { BookMarked, GitBranch, GitCommitHorizontal, GitPullRequest } from "lucide-react";
import type { ReactNode } from "react";

import { runSource } from "@/components/run/run-model";
import { focusRing } from "@/components/sdk/styles";
import type { RunDetail, UpdateHistoryRow } from "@/lib/api";
import { cn } from "@/lib/utils";

function SourceLink({ href, label, children }: {
  href: string | null;
  label: string;
  children: ReactNode;
}) {
  const style = "inline-flex min-w-0 items-center gap-1.5 wrap-anywhere";
  return href ? (
    <Button
      render={<a href={href} target="_blank" rel="noreferrer" />}
      aria-label={label}
      className={cn(style, "rounded-sm font-medium text-primary hover:underline", focusRing)}
    >
      {children}
    </Button>
  ) : (
    <span className={style}>{children}</span>
  );
}

export function RunSource({ run }: { run: RunDetail }) {
  const { pullRequest, commit, branch } = runSource(run.metadata);
  const repository = run.githubRepository;
  if (!repository && !pullRequest && !commit && !branch) return null;
  return (
    <div className="col-span-full min-w-0">
      <dt className="sr-only">Source</dt>
      <dd>
        <SourceLinks repository={repository} pullRequest={pullRequest} commit={commit} branch={branch} />
      </dd>
    </div>
  );
}

export function ActivitySource({ update, runIdentity }: { update: Pick<UpdateHistoryRow, "source" | "githubRepository">; runIdentity: string }) {
  const { pullRequest, commit } = runSource({ environment: update.source });
  if (!pullRequest && !commit) return null;
  return (
    <SourceLinks
      repository={update.githubRepository}
      pullRequest={pullRequest}
      commit={commit}
      runIdentity={runIdentity}
    />
  );
}

function SourceLinks({ repository, pullRequest, commit, branch, runIdentity }: {
  repository?: string | null;
  pullRequest: string | null;
  commit?: string | null;
  branch?: string;
  runIdentity?: string;
}) {
  const url = repository ? `https://github.com/${repository}` : null;
  const suffix = runIdentity ? ` on ${runIdentity}` : "";
  return (
    <div className={cn(
      "flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-muted-foreground",
      runIdentity && "mt-1.5",
    )}>
      {repository && !runIdentity && (
        <SourceLink href={url} label={`Open GitHub repository ${repository}`}>
          <BookMarked size={14} className="shrink-0" aria-hidden="true" />
          {repository}
        </SourceLink>
      )}
      {pullRequest && (
        <SourceLink
          href={url && `${url}/pull/${pullRequest}`}
          label={`Open PR #${pullRequest} in ${repository}${suffix}`}
        >
          <GitPullRequest size={14} aria-hidden="true" />
          PR #{pullRequest}
        </SourceLink>
      )}
      {branch && (
        <span className="inline-flex min-w-0 items-center gap-1.5 font-mono wrap-anywhere">
          <GitBranch size={14} className="shrink-0" aria-hidden="true" />
          {branch}
        </span>
      )}
      {commit && (
        <SourceLink
          href={url && `${url}/commit/${commit}`}
          label={`Open commit ${commit.slice(0, 7)} in ${repository}${suffix}`}
        >
          <GitCommitHorizontal size={14} aria-hidden="true" />
          <span className="font-mono" title={commit}>{commit.slice(0, 7)}</span>
        </SourceLink>
      )}
    </div>
  );
}
