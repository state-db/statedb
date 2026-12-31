export interface TablistOptions {
  tabAttr: string;
  panelAttr: string;
  onSelect?: (id: string, tab: HTMLButtonElement) => void;
  onUserSelect?: (id: string) => void;
}

export interface TablistController {
  activate: (id: string, focusTab?: boolean) => void;
}

export function initTablist(root: ParentNode, options: TablistOptions): TablistController {
  const tabs = Array.from(root.querySelectorAll<HTMLButtonElement>(`[${options.tabAttr}]`));
  const panels = Array.from(root.querySelectorAll<HTMLElement>(`[${options.panelAttr}]`));
  let currentId =
    tabs.find((btn) => btn.getAttribute("aria-selected") === "true")?.getAttribute(options.tabAttr) ??
    null;

  const activate = (id: string, focusTab = false) => {
    const selectedTab = tabs.find((btn) => btn.getAttribute(options.tabAttr) === id);
    if (!selectedTab) return;
    if (focusTab) selectedTab.focus();
    if (id === currentId) return;
    currentId = id;

    for (const btn of tabs) {
      const active = btn === selectedTab;
      btn.classList.toggle("is-active", active);
      btn.setAttribute("aria-selected", String(active));
      btn.tabIndex = active ? 0 : -1;
    }
    for (const panel of panels) {
      panel.hidden = panel.getAttribute(options.panelAttr) !== id;
    }
    options.onSelect?.(id, selectedTab);
  };

  const userActivate = (id: string, focusTab: boolean) => {
    activate(id, focusTab);
    options.onUserSelect?.(id);
  };

  tabs.forEach((btn, idx) => {
    btn.addEventListener("click", () => {
      const id = btn.getAttribute(options.tabAttr);
      if (id) userActivate(id, false);
    });
    btn.addEventListener("keydown", (event) => {
      let nextIdx = -1;
      if (event.key === "ArrowRight") nextIdx = (idx + 1) % tabs.length;
      else if (event.key === "ArrowLeft") nextIdx = (idx - 1 + tabs.length) % tabs.length;
      else if (event.key === "Home") nextIdx = 0;
      else if (event.key === "End") nextIdx = tabs.length - 1;
      if (nextIdx < 0) return;
      event.preventDefault();
      const nextId = tabs[nextIdx]?.getAttribute(options.tabAttr);
      if (nextId) userActivate(nextId, true);
    });
  });

  return { activate };
}

let activeCli = "pulumi";
const cliListeners = new Set<(id: string) => void>();

export function selectCli(id: string): void {
  if (id === activeCli) return;
  activeCli = id;
  for (const listener of cliListeners) {
    listener(id);
  }
}

export function onCliSelect(listener: (id: string) => void): void {
  cliListeners.add(listener);
}
