import { afterEach, describe, expect, mock, spyOn, test } from "bun:test";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";
import type { ReactNode } from "react";

import { api, NotFoundError, type TerraformProject, type Workspace } from "@/lib/api";
import { TerraformProjectPage, TerraformProjectsPage } from "@/routes/terraform-projects";
import { assertNoLabelCollisions } from "@/test/agent";
import { createTestRouter } from "@/test/dom";

let approveConfirm = false;
const agent = createAgent({ allow: (step) => !step.confirm || approveConfirm });

afterEach(() => {
  cleanup();
  mock.restore();
  approveConfirm = false;
  toast.dismiss();
});

function project(name: string, overrides: Partial<TerraformProject> = {}): TerraformProject {
  return { name, isDefault: false, workspaces: 0, canManage: true, ...overrides };
}

const PROJECTS = [
  project("default", { isDefault: true, workspaces: 2 }),
  project("network", { workspaces: 1 }),
  project("scratch"),
];

function workspace(name: string, projectName: string): Workspace {
  return {
    id: `ws-${name}`,
    kind: "tofu",
    org: "acme",
    project: projectName,
    projectCreatedAt: "2026-06-01T10:00:00Z",
    stack: name,
    version: 3,
    resourceCount: 4,
    lastUpdate: null,
    lock: null,
  };
}

function renderPage(element: () => ReactNode, path: string, projects = PROJECTS) {
  spyOn(api.terraformProjects, "list").mockImplementation(() => Promise.resolve(projects));
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const { Provider } = createTestRouter(
    () => <QueryClientProvider client={client}>{element()}</QueryClientProvider>,
    path,
  );
  render(<Provider />);
}

describe("Terraform projects page", () => {
  test("names every control and blocks deleting the default or a non-empty project", async () => {
    renderPage(() => <TerraformProjectsPage org="acme" />, "/console/acme/-/projects");
    await screen.findByRole("table", { name: "Terraform projects" });

    const labels = assertNoLabelCollisions(agent).map((entry) => entry.label);
    for (const label of [
      "Create project",
      "Open project network",
      "Rename project default",
      "Delete project scratch",
    ]) {
      expect(labels, `${label} is missing from the snapshot`).toContain(label);
    }
    expect(screen.getByRole("button", { name: "Delete project default" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "Delete project network" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "Delete project scratch" }).hasAttribute("disabled")).toBe(false);
    expect(screen.getByRole("link", { name: "Open project network" }).getAttribute("href")).toBe(
      "/console/acme/-/projects/network",
    );
  });

  test("validates a new project's name before creating it", async () => {
    const create = spyOn(api.terraformProjects, "create").mockImplementation((_, name) =>
      Promise.resolve(project(name)),
    );
    renderPage(() => <TerraformProjectsPage org="acme" />, "/console/acme/-/projects");
    const trigger = await screen.findByRole("button", { name: "Create project" });

    fireEvent.click(trigger);
    const dialog = await screen.findByRole("dialog", { name: "New Terraform project" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Create" }));
    await within(dialog).findByText("Enter a name.");
    expect(create).not.toHaveBeenCalled();

    const filled = await agent.act({
      steps: [
        { ref: "Project name", action: "setValue", args: ["edge"] },
        { ref: "Create", action: "press" },
      ],
    });
    expect(filled.ok, filled.error?.message).toBe(true);
    await waitFor(() => expect(create).toHaveBeenCalledWith("acme", "edge"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(document.activeElement).toBe(screen.getByRole("button", { name: "Create project" }));
  });

  test("renames a project", async () => {
    const rename = spyOn(api.terraformProjects, "rename").mockImplementation((_, __, name) =>
      Promise.resolve(project(name)),
    );
    renderPage(() => <TerraformProjectsPage org="acme" />, "/console/acme/-/projects");
    await screen.findByRole("table", { name: "Terraform projects" });

    const result = await agent.act({
      steps: [
        { ref: "Rename project default", action: "press" },
        { ref: "New project name", action: "setValue", args: ["main"] },
        { ref: "Save name", action: "press" },
      ],
    });
    expect(result.ok, result.error?.message).toBe(true);
    await waitFor(() => expect(rename).toHaveBeenCalledWith("acme", "default", "main"));
  });

  test("deletes an empty project only after the person approves", async () => {
    const remove = spyOn(api.terraformProjects, "delete").mockImplementation(() => Promise.resolve());
    renderPage(() => <TerraformProjectsPage org="acme" />, "/console/acme/-/projects");
    await screen.findByRole("table", { name: "Terraform projects" });

    const opened = await agent.act({ steps: [{ ref: "Delete project scratch", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    await screen.findByRole("alertdialog", { name: "Delete scratch?" });

    const steps = [{ ref: "Delete scratch?", action: "press", args: ["Delete forever"] }];
    expect((await agent.act({ steps })).ok).toBe(false);
    expect(remove).not.toHaveBeenCalled();

    approveConfirm = true;
    const confirmed = await agent.act({ steps });
    expect(confirmed.ok, confirmed.error?.message).toBe(true);
    await waitFor(() => expect(remove).toHaveBeenCalledWith("acme", "scratch"));
  });

  test("hides management from a member who cannot manage projects", async () => {
    renderPage(
      () => <TerraformProjectsPage org="acme" />,
      "/console/acme/-/projects",
      PROJECTS.map((p) => ({ ...p, canManage: false })),
    );
    await screen.findByRole("table", { name: "Terraform projects" });
    expect(screen.queryByRole("button", { name: "Create project" })).toBeNull();
    expect(screen.queryByRole("button", { name: /^Rename project/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /^Delete project/ })).toBeNull();
  });
});

describe("Terraform project page", () => {
  test("moves a workspace to another project", async () => {
    spyOn(api.workspaces, "list").mockImplementation(() =>
      Promise.resolve({ items: [workspace("vpc", "network")], page: 1, pageSize: 1, total: 1 }),
    );
    const move = spyOn(api.workspaces, "move").mockImplementation(() => Promise.resolve());
    renderPage(() => <TerraformProjectPage org="acme" project="network" />, "/console/acme/-/projects/network");
    await screen.findByRole("table", { name: "Workspaces in network" });

    const labels = assertNoLabelCollisions(agent).map((entry) => entry.label);
    expect(labels).toContain("Open workspace vpc");
    expect(screen.getByRole("link", { name: "Open workspace vpc" }).getAttribute("href")).toBe(
      "/console/acme/-/workspaces/vpc",
    );

    const opened = await agent.act({ steps: [{ ref: "Move workspace vpc", action: "press" }] });
    expect(opened.ok, opened.error?.message).toBe(true);
    const dialog = await screen.findByRole("dialog", { name: "Move vpc" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Confirm move" }));
    await within(dialog).findByText("Choose a project.");
    expect(move).not.toHaveBeenCalled();

    const moved = await agent.act({
      steps: [
        { ref: "Target project", action: "setValue", args: ["scratch"] },
        { ref: "Confirm move", action: "press" },
      ],
    });
    expect(moved.ok, moved.error?.message).toBe(true);
    await waitFor(() => expect(move).toHaveBeenCalledWith("acme", "vpc", "scratch"));
  });

  test("shows a workspace with encrypted state as encrypted, not as zero resources", async () => {
    spyOn(api.workspaces, "list").mockImplementation(() =>
      Promise.resolve({
        items: [{ ...workspace("vault", "network"), resourceCount: null }],
        page: 1,
        pageSize: 1,
        total: 1,
      }),
    );
    renderPage(() => <TerraformProjectPage org="acme" project="network" />, "/console/acme/-/projects/network");
    const table = await screen.findByRole("table", { name: "Workspaces in network" });
    expect(within(table).getByText("encrypted")).toBeTruthy();
    expect(within(table).queryByText("0")).toBeNull();
  });

  test("shows an empty project and a missing one", async () => {
    spyOn(api.workspaces, "list").mockImplementation(() => Promise.reject(new NotFoundError()));
    renderPage(() => <TerraformProjectPage org="acme" project="scratch" />, "/console/acme/-/projects/scratch");
    await screen.findByText("No workspaces");

    cleanup();
    renderPage(() => <TerraformProjectPage org="acme" project="gone" />, "/console/acme/-/projects/gone");
    await screen.findByText("No such project");
  });
});
