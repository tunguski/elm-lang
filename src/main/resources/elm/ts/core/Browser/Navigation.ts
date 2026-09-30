// Elm's `Browser.Navigation`.
//
// A `Key` exists in Elm to prove a program is a `Browser.application` — only such a program may
// change the URL without reloading. It carries no data, so the link back to the running program
// lives here instead: `Browser.application` registers its URL-change handler, and every navigation
// below tells it where the app has moved to.

import { c1, Cmd, cmd, List, Maybe, Unit } from "../Kernel";

export type Key = { $: "Key"; _: [] };

/** The one key value; a program that is not a `Browser.application` never gets hold of it. */
export const key: Key = { $: "Key", _: [] };

let listener: ((href: string) => void) | null = null;

/** Called by the target's `Browser.application`, so navigation reaches `onUrlChange`. */
export function onUrlChange(f: (href: string) => void): () => void {
  listener = f;
  const onPop = () => f(window.location.href);
  window.addEventListener("popstate", onPop);
  return () => {
    window.removeEventListener("popstate", onPop);
    if (listener === f) {
      listener = null;
    }
  };
}

function announce(): void {
  listener?.(window.location.href);
}

export function pushUrl(k: Key): <msg>(url: string) => Cmd<msg> {
  return <msg>(url: string) =>
    cmd<msg>(() => {
      window.history.pushState({}, "", url);
      announce();
    });
}

export function replaceUrl(k: Key): <msg>(url: string) => Cmd<msg> {
  return <msg>(url: string) =>
    cmd<msg>(() => {
      window.history.replaceState({}, "", url);
      announce();
    });
}

export function back(k: Key): <msg>(n: number) => Cmd<msg> {
  return <msg>(n: number) => cmd<msg>(() => window.history.go(-n));
}

export function forward(k: Key): <msg>(n: number) => Cmd<msg> {
  return <msg>(n: number) => cmd<msg>(() => window.history.go(n));
}

/** Leaves the app entirely — a full page load, so no `onUrlChange` follows. */
export function load<msg>(url: string): Cmd<msg> {
  return cmd<msg>(() => {
    window.location.href = url;
  });
}

// `reload` and `reloadAndSkipCache` are values in Elm, not functions.
export const reload: Cmd<never> = cmd(() => window.location.reload());

export const reloadAndSkipCache: Cmd<never> = cmd(() => window.location.reload());

// --- elm-lang extensions (see docs/backends.md) ---------------------------

/** Goes back if there is history to go back to, and to `fallback` otherwise. */
export function backOr<msg>(fallback: string): Cmd<msg> {
  return cmd<msg>(() => {
    if (window.history.length > 1) {
      window.history.back();
    } else {
      window.location.href = fallback;
    }
  });
}

export function getHash<msg>(toMsg: (hash: string) => msg): Cmd<msg> {
  return cmd<msg>((dispatch) => dispatch(toMsg(window.location.hash.replace(/^#/, ""))));
}

export function setHash<msg>(hash: string): Cmd<msg> {
  return cmd<msg>(() => {
    window.location.hash = hash;
    announce();
  });
}
