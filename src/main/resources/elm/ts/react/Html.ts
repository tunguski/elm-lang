// Elm's `Html`, rendered by React.
//
// Output is real React elements — not a virtual DOM of our own that React then displays — so React's
// reconciler, keys, DevTools and any hand-written React component you drop in all work normally.
//
// Messages reach the update loop through a dispatch context rather than through closures baked into
// the tree. That is what makes `Html.map` expressible: it cannot rewrite handlers in a tree that has
// already been built, but it can render its child under a dispatch that wraps every message in `f`.
// Elements with no event handlers skip the indirection and become plain React elements.

import { createContext, createElement, Fragment, ReactNode, useContext } from "react";
import { List, toArray } from "./Kernel";
import { Attribute, Handler, hasEvents } from "./Html/Internal";

export type { Attribute };

/**
 * A rendered node. The message type is phantom — React has no place to carry it — which is safe
 * because the Elm source was type-checked before this file was ever reached.
 */
export type Html<msg> = ReactNode;

export type Svg<msg> = ReactNode;

export const DispatchContext = createContext<(msg: any) => void>(() => {});

/** Provided by the target's `Browser` runtime, so views can dispatch without taking a parameter. */
export function useDispatch<msg>(): (msg: msg) => void {
  return useContext(DispatchContext);
}

// ------------------------------------------------------------ props

/** Attribute names React spells differently from HTML. */
const ATTR_NAMES: Record<string, string> = {
  class: "className",
  for: "htmlFor",
  tabindex: "tabIndex",
  colspan: "colSpan",
  rowspan: "rowSpan",
  autocomplete: "autoComplete",
  readonly: "readOnly",
  autofocus: "autoFocus",
  maxlength: "maxLength",
  minlength: "minLength",
  spellcheck: "spellCheck",
  contenteditable: "contentEditable",
  novalidate: "noValidate",
  enctype: "encType",
  srcset: "srcSet",
  crossorigin: "crossOrigin",
  datetime: "dateTime",
  accesskey: "accessKey",
  usemap: "useMap",
  formaction: "formAction",
};

/** DOM event names React spells differently, including the two Elm handlers that are not events. */
const EVENT_NAMES: Record<string, string> = {
  click: "onClick",
  dblclick: "onDoubleClick",
  input: "onChange",
  check: "onChange",
  change: "onChange",
  submit: "onSubmit",
};

function propName(name: string): string {
  if (ATTR_NAMES[name] !== undefined) {
    return ATTR_NAMES[name];
  }
  // `data-*` and `aria-*` are passed through verbatim, as React expects.
  return name;
}

function eventName(name: string): string {
  if (EVENT_NAMES[name] !== undefined) {
    return EVENT_NAMES[name];
  }
  return "on" + name.charAt(0).toUpperCase() + name.slice(1);
}

function listener<msg>(handler: Handler<msg>, dispatch: (m: msg) => void) {
  return (e: any) => {
    if (handler.stopPropagation) {
      e.stopPropagation();
    }
    if (handler.preventDefault) {
      e.preventDefault();
    }
    const msg = handler.run(e);
    if (msg !== null) {
      dispatch(msg);
    }
  };
}

const noop = () => {};

function toProps<msg>(
  attrs: ReadonlyArray<Attribute<msg>>,
  dispatch: ((m: msg) => void) | null,
): Record<string, unknown> {
  const props: Record<string, unknown> = {};
  let style: Record<string, string> | null = null;
  for (const a of attrs) {
    switch (a.$) {
      case "attr":
        props[propName(a.name)] = a.value;
        break;
      case "prop":
        props[propName(a.name)] = a.value;
        break;
      case "style":
        style = style ?? {};
        style[styleKey(a.name)] = a.value;
        break;
      case "event":
        if (dispatch !== null) {
          props[eventName(a.name)] = listener(a.handler, dispatch);
        }
        break;
    }
  }
  if (style !== null) {
    props.style = style;
  }
  // React warns about a `value`/`checked` with no change handler. Elm's semantics for a field with
  // no `onInput` *is* that it never changes, so a no-op handler is the faithful translation.
  if ((props.value !== undefined || props.checked !== undefined) && props.onChange === undefined) {
    props.onChange = noop;
  }
  return props;
}

function styleKey(name: string): string {
  return name.replace(/-([a-z])/g, (_, c: string) => c.toUpperCase());
}

// ------------------------------------------------------------ elements

/** An element that has handlers: a component, so it can read the dispatch in context. */
function ElmNode<msg>(props: {
  tag: string;
  attrs: ReadonlyArray<Attribute<msg>>;
  kids: ReadonlyArray<ReactNode>;
}): ReactNode {
  const dispatch = useContext(DispatchContext);
  return createElement(props.tag, toProps(props.attrs, dispatch), ...props.kids);
}

/** `Html.map`: renders its child under a dispatch that routes every message through `f`. */
function MsgMap<a, b>(props: { f: (a: a) => b; child: ReactNode }): ReactNode {
  const outer = useContext(DispatchContext);
  const inner = (m: a) => outer(props.f(m));
  return createElement(DispatchContext.Provider, { value: inner }, props.child);
}

export type NodeFn = <msg>(
  attrs: List<Attribute<msg>>,
) => (kids: List<Html<msg>>) => Html<msg>;

export function node(tag: string): NodeFn {
  return <msg>(attrs: List<Attribute<msg>>) =>
    (kids: List<Html<msg>>): Html<msg> => {
      const as = toArray(attrs);
      const ks = toArray(kids);
      return hasEvents(as)
        ? createElement(ElmNode<msg>, { tag, attrs: as, kids: ks })
        : createElement(tag, toProps(as, null), ...ks);
    };
}

export function text(s: string): Html<never> {
  return s;
}

export function map<a, b>(f: (a: a) => b): (child: Html<a>) => Html<b> {
  return (child) => createElement(MsgMap<a, b>, { f, child });
}

/** Several nodes where one is expected, without introducing a wrapper element. */
export function fragment<msg>(kids: List<Html<msg>>): Html<msg> {
  return createElement(Fragment, null, ...toArray(kids));
}

const HTML_TAGS = [
  "div", "span", "p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "a", "img", "button",
  "input", "label", "form", "section", "header", "footer", "nav", "br", "hr", "table", "thead",
  "tbody", "tr", "td", "th", "pre", "code", "strong", "em", "i", "b", "small", "select", "option",
  "textarea", "canvas", "audio", "video", "fieldset", "legend", "figure", "blockquote", "cite",
  "figcaption", "caption", "abbr", "address", "article", "aside", "details", "summary", "mark",
  "time", "u", "s", "sub", "sup", "kbd", "samp", "dl", "dt", "dd", "menu", "progress", "meter",
  "output", "datalist", "iframe", "embed", "colgroup", "col", "tfoot", "optgroup", "source",
  "track", "param", "ins", "del", "dfn", "q", "ruby", "rt", "rp", "bdi", "bdo", "wbr",
] as const;

type HtmlTag = (typeof HTML_TAGS)[number];

export const {
  div, span, p, h1, h2, h3, h4, h5, h6, ul, ol, li, a, img, button, input, label, form, section,
  header, footer, nav, br, hr, table, thead, tbody, tr, td, th, pre, code, strong, em, i, b, small,
  select, option, textarea, canvas, audio, video, fieldset, legend, figure, blockquote, cite,
  figcaption, caption, abbr, address, article, aside, details, summary, mark, time, u, s, sub, sup,
  kbd, samp, dl, dt, dd, menu, progress, meter, output, datalist, iframe, embed, colgroup, col,
  tfoot, optgroup, source, track, param, ins, del, dfn, q, ruby, rt, rp, bdi, bdo, wbr,
} = Object.fromEntries(HTML_TAGS.map((t) => [t, node(t)])) as Record<HtmlTag, NodeFn>;

// Elm renames the tags whose names are keywords.
export const main_ = node("main");
export const var_ = node("var");
export const object_ = node("object");
