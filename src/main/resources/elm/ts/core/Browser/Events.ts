// Elm's `Browser.Events`.
//
// Each of these is a `Sub`, which the runtime starts and stops as `subscriptions` asks for it. The
// decoder-taking ones run their decoder over the DOM event object and ignore the event when it
// fails — the same "a failing decoder means no message" rule `Html.Events.on` follows.

import { c0, Sub } from "../Kernel";
import { Decoder } from "../Json/Decode";
import { millisToPosix, Posix } from "../Time";

export type Visibility = { $: "Visible"; _: [] } | { $: "Hidden"; _: [] };

/** A subscription to one DOM event on a target, keyed so the runtime can tell them apart. */
function on<msg>(
  key: string,
  target: EventTarget,
  event: string,
  toMsg: (e: any) => msg | null,
): Sub<msg> {
  return {
    $: "Sub",
    subs: [
      {
        key,
        start: (dispatch) => {
          const handler = (e: Event) => {
            const msg = toMsg(e);
            if (msg !== null) {
              dispatch(msg);
            }
          };
          target.addEventListener(event, handler);
          return () => target.removeEventListener(event, handler);
        },
      },
    ],
  };
}

function decoded<msg>(key: string, target: EventTarget, event: string, d: Decoder<msg>): Sub<msg> {
  return on(key, target, event, (e) => {
    const r = d.run(e);
    return r.$ === "Ok" ? r._[0] : null;
  });
}

export function onKeyDown<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onKeyDown", window.document, "keydown", d);
}

export function onKeyUp<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onKeyUp", window.document, "keyup", d);
}

export function onKeyPress<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onKeyPress", window.document, "keypress", d);
}

export function onClick<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onClick", window.document, "click", d);
}

export function onMouseMove<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onMouseMove", window.document, "mousemove", d);
}

export function onMouseDown<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onMouseDown", window.document, "mousedown", d);
}

export function onMouseUp<msg>(d: Decoder<msg>): Sub<msg> {
  return decoded("Browser.Events.onMouseUp", window.document, "mouseup", d);
}

export function onResize<msg>(toMsg: (w: number) => (h: number) => msg): Sub<msg> {
  return on("Browser.Events.onResize", window, "resize", () =>
    toMsg(window.innerWidth)(window.innerHeight),
  );
}

export function onVisibilityChange<msg>(toMsg: (v: Visibility) => msg): Sub<msg> {
  return on("Browser.Events.onVisibilityChange", window.document, "visibilitychange", () =>
    toMsg(c0(window.document.hidden ? "Hidden" : "Visible") as Visibility),
  );
}

export function onAnimationFrame<msg>(toMsg: (t: Posix) => msg): Sub<msg> {
  return {
    $: "Sub",
    subs: [
      {
        key: "Browser.Events.onAnimationFrame",
        start: (dispatch) => {
          let running = true;
          const tick = () => {
            if (!running) {
              return;
            }
            dispatch(toMsg(millisToPosix(Date.now())));
            requestAnimationFrame(tick);
          };
          requestAnimationFrame(tick);
          return () => {
            running = false;
          };
        },
      },
    ],
  };
}

export function onAnimationFrameDelta<msg>(toMsg: (delta: number) => msg): Sub<msg> {
  return {
    $: "Sub",
    subs: [
      {
        key: "Browser.Events.onAnimationFrameDelta",
        start: (dispatch) => {
          let running = true;
          let previous = performance.now();
          const tick = (now: number) => {
            if (!running) {
              return;
            }
            dispatch(toMsg(now - previous));
            previous = now;
            requestAnimationFrame(tick);
          };
          requestAnimationFrame(tick);
          return () => {
            running = false;
          };
        },
      },
    ],
  };
}
