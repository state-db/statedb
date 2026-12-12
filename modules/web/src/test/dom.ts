import { JSDOM } from "jsdom";
import {
  createMemoryHistory,
  createRootRoute,
  createRouter,
  RouterProvider,
} from "@tanstack/react-router";
import { createElement, type ReactNode } from "react";

declare global {
  var __UI_SDK_STRICT__: boolean | undefined;
}

const SKIP_KEYS = new Set([
  "undefined",
  "NaN",
  "Infinity",
  "eval",
  "Function",
  "Object",
  "Array",
  "String",
  "Number",
  "Boolean",
  "Symbol",
  "BigInt",
  "Error",
  "TypeError",
  "RangeError",
  "SyntaxError",
  "ReferenceError",
  "URIError",
  "EvalError",
  "Promise",
  "Map",
  "Set",
  "WeakMap",
  "WeakSet",
  "RegExp",
  "Date",
  "Math",
  "JSON",
  "Reflect",
  "Proxy",
  "ArrayBuffer",
  "DataView",
  "Int8Array",
  "Uint8Array",
  "Uint8ClampedArray",
  "Int16Array",
  "Uint16Array",
  "Int32Array",
  "Uint32Array",
  "Float32Array",
  "Float64Array",
  "BigInt64Array",
  "BigUint64Array",
  "console",
  "setTimeout",
  "clearTimeout",
  "setInterval",
  "clearInterval",
  "queueMicrotask",
  "structuredClone",
  "fetch",
  "Headers",
  "Request",
  "Response",
  "URL",
  "URLSearchParams",
  "crypto",
  "performance",
]);

const FORCE_WINDOW_KEYS = new Set([
  "window",
  "self",
  "document",
  "navigator",
  "location",
  "history",
  "Event",
  "EventTarget",
  "CustomEvent",
  "UIEvent",
  "MouseEvent",
  "KeyboardEvent",
  "FocusEvent",
  "InputEvent",
  "AbortController",
  "AbortSignal",
  "HTMLElement",
  "Element",
  "Node",
]);

let installed = false;
let mediaMatcher: (query: string) => boolean = () => false;
const mediaListeners = new Set<() => void>();

/** Decides which media queries match, and notifies subscribers. Reset with `setMediaMatches(() => false)`. */
export function setMediaMatches(matcher: (query: string) => boolean) {
  mediaMatcher = matcher;
  for (const listener of [...mediaListeners]) listener();
}

export function setupDom() {
  if (installed) return;
  installed = true;

  const dom = new JSDOM("<!doctype html><html><body></body></html>", {
    url: "http://localhost:5173/console/acme/platform/prod",
    pretendToBeVisual: true,
  });

  const win = dom.window as unknown as Record<string, unknown>;

  for (const key of Object.getOwnPropertyNames(win)) {
    if (SKIP_KEYS.has(key) && !FORCE_WINDOW_KEYS.has(key)) continue;
    if (key in globalThis && !FORCE_WINDOW_KEYS.has(key)) continue;
    try {
      const desc = Object.getOwnPropertyDescriptor(win, key);
      if (!desc) continue;
      Object.defineProperty(globalThis, key, {
        value: win[key],
        configurable: true,
        writable: true,
      });
    } catch {
      // Ignore non-configurable host globals.
    }
  }

  Object.defineProperty(globalThis, "window", {
    value: dom.window,
    configurable: true,
    writable: true,
  });
  Object.defineProperty(globalThis, "document", {
    value: dom.window.document,
    configurable: true,
    writable: true,
  });
  Object.defineProperty(globalThis, "navigator", {
    value: dom.window.navigator,
    configurable: true,
    writable: true,
  });

  if (!("PointerEvent" in globalThis)) {
    Object.defineProperty(globalThis, "PointerEvent", {
      value: dom.window.MouseEvent,
      configurable: true,
      writable: true,
    });
  }

  Object.defineProperty(dom.window, "matchMedia", {
    writable: true,
    value: (query: string) => ({
      get matches() {
        return mediaMatcher(query);
      },
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: (_type: string, listener: () => void) => mediaListeners.add(listener),
      removeEventListener: (_type: string, listener: () => void) => mediaListeners.delete(listener),
      dispatchEvent: () => false,
    }),
  });
  Object.defineProperty(globalThis, "matchMedia", {
    writable: true,
    configurable: true,
    value: dom.window.matchMedia,
  });

  globalThis.__UI_SDK_STRICT__ = true;

  // jsdom lacks popover, animation, visibility, and ResizeObserver APIs that ui-sdk reads.
  dom.window.scrollTo = () => {};
  dom.window.HTMLElement.prototype.showPopover = function () {};
  dom.window.HTMLElement.prototype.hidePopover = function () {};
  dom.window.Element.prototype.getAnimations = () => [];
  dom.window.Element.prototype.scrollIntoView = function () {};
  dom.window.Element.prototype.checkVisibility = () => true;
  dom.window.Element.prototype.getClientRects = () => [] as unknown as DOMRectList;
  dom.window.document.elementFromPoint = () => null;
  dom.window.document.elementsFromPoint = () => [];
  globalThis.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  };
  dom.window.document.head.append(
    Object.assign(dom.window.document.createElement("style"), {
      textContent: "[popover] { display: block !important }",
    }),
  );
}

setupDom();

export function createTestRouter(
  renderElement: () => ReactNode,
  initialPath = "/console/acme/platform/prod",
) {
  const rootRoute = createRootRoute({
    component: () => renderElement(),
  });
  const router = createRouter({
    routeTree: rootRoute,
    history: createMemoryHistory({ initialEntries: [initialPath] }),
  });
  return {
    router,
    Provider: () => createElement(RouterProvider, { router }),
  };
}
