// The URL-driven half of `Browser.application`, shared by every framework target.
//
// None of this is framework-specific: intercepting link clicks, watching history and handing the
// program its `Key` work the same whether React, Mithril or Angular paints the result. Each target
// only adds how a model becomes a page.

import { c0, Cmd, list, Sub, subBatch, Tuple2 } from "./Kernel";
import { key, Key, onUrlChange as listenForUrlChange } from "./Browser/Navigation";
import { Program as RuntimeProgram } from "./Runtime";
import { fromString, Url } from "./Url";

export type UrlRequest = { $: "Internal"; _: [Url] } | { $: "External"; _: [string] };

export type ApplicationSpec<flags, model, msg> = {
  init: (flags: flags) => (url: Url) => (key: Key) => Tuple2<model, Cmd<msg>>;
  update: (msg: msg) => (model: model) => Tuple2<model, Cmd<msg>>;
  subscriptions: (model: model) => Sub<msg>;
  onUrlRequest: (request: UrlRequest) => msg;
  onUrlChange: (url: Url) => msg;
};

/** The current location, parsed. Falls back to a minimal record for a non-http page (file://). */
export function currentUrl(): Url {
  const parsed = fromString(window.location.href);
  if (parsed.$ === "Just") {
    return parsed._[0];
  }
  return {
    protocol: c0("Http") as Url["protocol"],
    host: window.location.hostname,
    port_: c0("Nothing"),
    path: window.location.pathname,
    query: c0("Nothing"),
    fragment: c0("Nothing"),
  };
}

/**
 * A subscription that reports navigation to the program.
 *
 * It is a subscription rather than a one-off side effect at start-up so the runtime's own
 * start/stop bookkeeping unregisters the listeners when the program stops — which is what makes a
 * mounted app tear down cleanly in a test.
 */
function navigation<msg>(spec: {
  onUrlChange: (url: Url) => msg;
  onUrlRequest: (request: UrlRequest) => msg;
}): Sub<msg> {
  return {
    $: "Sub",
    subs: [
      {
        key: "Browser.application.navigation",
        start: (dispatch) => {
          const stopHistory = listenForUrlChange(() => dispatch(spec.onUrlChange(currentUrl())));

          // Elm hands every in-page link click to `onUrlRequest` instead of letting the browser
          // navigate, so the program decides whether it is a route change or a real page load.
          const onClick = (e: MouseEvent) => {
            if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) {
              return;
            }
            const anchor = (e.target as Element | null)?.closest?.("a");
            if (anchor === null || anchor === undefined) {
              return;
            }
            const href = anchor.getAttribute("href");
            if (href === null || anchor.hasAttribute("download") || anchor.target === "_blank") {
              return;
            }
            const resolved = new URL(href, window.location.href);
            const internal = resolved.origin === window.location.origin;
            e.preventDefault();
            const parsed = fromString(resolved.href);
            dispatch(
              spec.onUrlRequest(
                internal && parsed.$ === "Just"
                  ? ({ $: "Internal", _: [parsed._[0]] } as UrlRequest)
                  : ({ $: "External", _: [resolved.href] } as UrlRequest),
              ),
            );
          };
          window.document.addEventListener("click", onClick);

          return () => {
            stopHistory();
            window.document.removeEventListener("click", onClick);
          };
        },
      },
    ],
  };
}

/** Turns an application spec into the behaviour `Runtime.createStore` drives. */
export function applicationRuntime<flags, model, msg>(
  spec: ApplicationSpec<flags, model, msg>,
): RuntimeProgram<flags, model, msg> {
  return {
    init: (flags) => spec.init(flags)(currentUrl())(key),
    update: spec.update,
    // The navigation subscription is always on, alongside whatever the program asks for.
    subscriptions: (model) => subBatch(list([spec.subscriptions(model), navigation(spec)])),
  };
}
