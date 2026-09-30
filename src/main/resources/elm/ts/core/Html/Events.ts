// Elm's `Html.Events`. Framework-neutral, like `Html.Attributes`: a handler is data describing what
// message a DOM event produces, and each target decides how to attach it.

import { Tuple2 } from "../Kernel";
import { Decoder } from "../Json/Decode";
import { Attribute, event } from "./Internal";

/** An event that always produces the same message. */
const plain =
  (name: string) =>
  <msg>(msg: msg): Attribute<msg> =>
    event(name, () => msg);

export const onClick = plain("click");
export const onSubmit = <msg>(msg: msg): Attribute<msg> =>
  event("submit", () => msg, { preventDefault: true });
export const onDoubleClick = plain("dblclick");
export const onMouseDown = plain("mousedown");
export const onMouseUp = plain("mouseup");
export const onMouseEnter = plain("mouseenter");
export const onMouseLeave = plain("mouseleave");
export const onMouseOver = plain("mouseover");
export const onMouseOut = plain("mouseout");
export const onFocus = plain("focus");
export const onBlur = plain("blur");

export function onInput<msg>(toMsg: (value: string) => msg): Attribute<msg> {
  return event("input", (e) => toMsg(e.target.value));
}

export function onCheck<msg>(toMsg: (checked: boolean) => msg): Attribute<msg> {
  return event("check", (e) => toMsg(e.target.checked));
}

// --- decoder-driven handlers ---------------------------------------------
//
// These run a `Json.Decode` decoder over the DOM event object. A decoder that fails means no
// message, which is how Elm lets a handler decline an event it does not care about.

export function on(name: string): <msg>(decoder: Decoder<msg>) => Attribute<msg> {
  return <msg>(decoder: Decoder<msg>) =>
    event<msg>(name, (e) => {
      const r = decoder.run(e);
      return r.$ === "Ok" ? r._[0] : null;
    });
}

/** The decoder yields `( msg, Bool )`; the flag says whether to call `preventDefault`. */
export function preventDefaultOn(
  name: string,
): <msg>(decoder: Decoder<Tuple2<msg, boolean>>) => Attribute<msg> {
  return <msg>(decoder: Decoder<Tuple2<msg, boolean>>) =>
    event<msg>(
      name,
      (e) => {
        const r = decoder.run(e);
        if (r.$ !== "Ok") {
          return null;
        }
        if (r._[0].vs[1]) {
          e.preventDefault();
        }
        return r._[0].vs[0];
      },
    );
}

/** The decoder yields `( msg, Bool )`; the flag says whether to call `stopPropagation`. */
export function stopPropagationOn(
  name: string,
): <msg>(decoder: Decoder<Tuple2<msg, boolean>>) => Attribute<msg> {
  return <msg>(decoder: Decoder<Tuple2<msg, boolean>>) =>
    event<msg>(
      name,
      (e) => {
        const r = decoder.run(e);
        if (r.$ !== "Ok") {
          return null;
        }
        if (r._[0].vs[1]) {
          e.stopPropagation();
        }
        return r._[0].vs[0];
      },
    );
}
