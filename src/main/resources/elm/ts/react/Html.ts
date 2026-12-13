// Elm's `Html`, rendered by React.
//
// Output is real React elements — not a virtual DOM of our own that React then displays — so React's
// reconciler, keys, DevTools and any hand-written React component you drop in all work normally.
//
// Messages reach the update loop through a dispatch context rather than through closures baked into
// the tree. That is what makes `Html.map` expressible: it cannot rewrite handlers in a tree that has
// already been built, but it can render its child under a dispatch that wraps every message in `f`.
// Elements with no event handlers skip the indirection and become plain React elements.

import { createContext, createElement, Fragment, ReactNode, useCallback, useContext } from "react";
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

const STYLE_KEY_CACHE = new Map<string, string>();
const STYLE_DASH_RE = /-([a-z])/g;

function styleKey(name: string): string {
  let cached = STYLE_KEY_CACHE.get(name);
  if (cached === undefined) {
    cached = name.indexOf("-") < 0 ? name : name.replace(STYLE_DASH_RE, (_, c: string) => c.toUpperCase());
    STYLE_KEY_CACHE.set(name, cached);
  }
  return cached;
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

/** `Html.map`: renders its child under a memoized dispatch that routes every message through `f`. */
function MsgMap<a, b>(props: { f: (a: a) => b; child: ReactNode }): ReactNode {
  const outer = useContext(DispatchContext);
  const { f } = props;
  const inner = useCallback((m: a) => outer(f(m)), [outer, f]);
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

// Individual /*#__PURE__*/ exports so Vite/Rollup/esbuild can tree-shake unused HTML tags.
export const div: NodeFn = /*#__PURE__*/ node("div");
export const span: NodeFn = /*#__PURE__*/ node("span");
export const p: NodeFn = /*#__PURE__*/ node("p");
export const h1: NodeFn = /*#__PURE__*/ node("h1");
export const h2: NodeFn = /*#__PURE__*/ node("h2");
export const h3: NodeFn = /*#__PURE__*/ node("h3");
export const h4: NodeFn = /*#__PURE__*/ node("h4");
export const h5: NodeFn = /*#__PURE__*/ node("h5");
export const h6: NodeFn = /*#__PURE__*/ node("h6");
export const ul: NodeFn = /*#__PURE__*/ node("ul");
export const ol: NodeFn = /*#__PURE__*/ node("ol");
export const li: NodeFn = /*#__PURE__*/ node("li");
export const a: NodeFn = /*#__PURE__*/ node("a");
export const img: NodeFn = /*#__PURE__*/ node("img");
export const button: NodeFn = /*#__PURE__*/ node("button");
export const input: NodeFn = /*#__PURE__*/ node("input");
export const label: NodeFn = /*#__PURE__*/ node("label");
export const form: NodeFn = /*#__PURE__*/ node("form");
export const section: NodeFn = /*#__PURE__*/ node("section");
export const header: NodeFn = /*#__PURE__*/ node("header");
export const footer: NodeFn = /*#__PURE__*/ node("footer");
export const nav: NodeFn = /*#__PURE__*/ node("nav");
export const br: NodeFn = /*#__PURE__*/ node("br");
export const hr: NodeFn = /*#__PURE__*/ node("hr");
export const table: NodeFn = /*#__PURE__*/ node("table");
export const thead: NodeFn = /*#__PURE__*/ node("thead");
export const tbody: NodeFn = /*#__PURE__*/ node("tbody");
export const tr: NodeFn = /*#__PURE__*/ node("tr");
export const td: NodeFn = /*#__PURE__*/ node("td");
export const th: NodeFn = /*#__PURE__*/ node("th");
export const pre: NodeFn = /*#__PURE__*/ node("pre");
export const code: NodeFn = /*#__PURE__*/ node("code");
export const strong: NodeFn = /*#__PURE__*/ node("strong");
export const em: NodeFn = /*#__PURE__*/ node("em");
export const i: NodeFn = /*#__PURE__*/ node("i");
export const b: NodeFn = /*#__PURE__*/ node("b");
export const small: NodeFn = /*#__PURE__*/ node("small");
export const select: NodeFn = /*#__PURE__*/ node("select");
export const option: NodeFn = /*#__PURE__*/ node("option");
export const textarea: NodeFn = /*#__PURE__*/ node("textarea");
export const canvas: NodeFn = /*#__PURE__*/ node("canvas");
export const audio: NodeFn = /*#__PURE__*/ node("audio");
export const video: NodeFn = /*#__PURE__*/ node("video");
export const fieldset: NodeFn = /*#__PURE__*/ node("fieldset");
export const legend: NodeFn = /*#__PURE__*/ node("legend");
export const figure: NodeFn = /*#__PURE__*/ node("figure");
export const blockquote: NodeFn = /*#__PURE__*/ node("blockquote");
export const cite: NodeFn = /*#__PURE__*/ node("cite");
export const figcaption: NodeFn = /*#__PURE__*/ node("figcaption");
export const caption: NodeFn = /*#__PURE__*/ node("caption");
export const abbr: NodeFn = /*#__PURE__*/ node("abbr");
export const address: NodeFn = /*#__PURE__*/ node("address");
export const article: NodeFn = /*#__PURE__*/ node("article");
export const aside: NodeFn = /*#__PURE__*/ node("aside");
export const details: NodeFn = /*#__PURE__*/ node("details");
export const summary: NodeFn = /*#__PURE__*/ node("summary");
export const mark: NodeFn = /*#__PURE__*/ node("mark");
export const time: NodeFn = /*#__PURE__*/ node("time");
export const u: NodeFn = /*#__PURE__*/ node("u");
export const s: NodeFn = /*#__PURE__*/ node("s");
export const sub: NodeFn = /*#__PURE__*/ node("sub");
export const sup: NodeFn = /*#__PURE__*/ node("sup");
export const kbd: NodeFn = /*#__PURE__*/ node("kbd");
export const samp: NodeFn = /*#__PURE__*/ node("samp");
export const dl: NodeFn = /*#__PURE__*/ node("dl");
export const dt: NodeFn = /*#__PURE__*/ node("dt");
export const dd: NodeFn = /*#__PURE__*/ node("dd");
export const menu: NodeFn = /*#__PURE__*/ node("menu");
export const progress: NodeFn = /*#__PURE__*/ node("progress");
export const meter: NodeFn = /*#__PURE__*/ node("meter");
export const output: NodeFn = /*#__PURE__*/ node("output");
export const datalist: NodeFn = /*#__PURE__*/ node("datalist");
export const iframe: NodeFn = /*#__PURE__*/ node("iframe");
export const embed: NodeFn = /*#__PURE__*/ node("embed");
export const colgroup: NodeFn = /*#__PURE__*/ node("colgroup");
export const col: NodeFn = /*#__PURE__*/ node("col");
export const tfoot: NodeFn = /*#__PURE__*/ node("tfoot");
export const optgroup: NodeFn = /*#__PURE__*/ node("optgroup");
export const source: NodeFn = /*#__PURE__*/ node("source");
export const track: NodeFn = /*#__PURE__*/ node("track");
export const param: NodeFn = /*#__PURE__*/ node("param");
export const ins: NodeFn = /*#__PURE__*/ node("ins");
export const del: NodeFn = /*#__PURE__*/ node("del");
export const dfn: NodeFn = /*#__PURE__*/ node("dfn");
export const q: NodeFn = /*#__PURE__*/ node("q");
export const ruby: NodeFn = /*#__PURE__*/ node("ruby");
export const rt: NodeFn = /*#__PURE__*/ node("rt");
export const rp: NodeFn = /*#__PURE__*/ node("rp");
export const bdi: NodeFn = /*#__PURE__*/ node("bdi");
export const bdo: NodeFn = /*#__PURE__*/ node("bdo");
export const wbr: NodeFn = /*#__PURE__*/ node("wbr");

// Elm renames the tags whose names are keywords.
export const main_: NodeFn = /*#__PURE__*/ node("main");
export const var_: NodeFn = /*#__PURE__*/ node("var");
export const object_: NodeFn = /*#__PURE__*/ node("object");
