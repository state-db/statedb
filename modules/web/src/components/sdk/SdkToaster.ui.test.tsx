import { afterEach, describe, expect, test } from "bun:test";
import { act, cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { createAgent } from "@ui-sdk/react/agent";
import { toast } from "@ui-sdk/react/toast";

import { SdkCopyButton, SdkToaster } from "@/components/sdk/controls";

const agent = createAgent();

afterEach(() => {
  act(() => {
    toast.dismiss();
  });
  cleanup();
});

describe("SdkToaster", () => {
  test("shows a toast's title and description and exposes them to agents", async () => {
    render(<SdkToaster />);

    act(() => {
      toast.error("Could not unlock stack", { description: "lock is held by another update" });
    });

    const shown = await screen.findByText("Could not unlock stack");
    const item = shown.closest('[data-slot="toast"]');
    expect(item?.getAttribute("data-type")).toBe("error");
    expect(within(item as HTMLElement).getByText("lock is held by another update")).toBeTruthy();

    const text = JSON.stringify(agent.snapshot());
    expect(text).toContain("Could not unlock stack");
  });

  test("dismisses every toast at once", async () => {
    render(<SdkToaster />);

    act(() => {
      toast("Stack deleted");
      toast.success("Compaction queued");
    });
    await screen.findByText("Compaction queued");

    act(() => {
      toast.dismiss();
    });

    await waitFor(() => {
      expect(screen.queryByText("Stack deleted")).toBeNull();
      expect(screen.queryByText("Compaction queued")).toBeNull();
    });
  });

  test("announces a copy through the toaster", async () => {
    Object.defineProperty(navigator, "clipboard", {
      configurable: true,
      value: { writeText: () => Promise.resolve() },
    });
    render(
      <>
        <SdkCopyButton value="stack-uuid" label="Copy stack UUID" />
        <SdkToaster />
      </>,
    );

    await userEvent.click(screen.getByRole("button", { name: "Copy stack UUID" }));

    expect((await screen.findByText("Copied")).closest('[data-slot="toast"]')?.getAttribute("data-type")).toBe("success");
  });
});
