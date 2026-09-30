// Elm's `Html`, rendered by Mithril.
//
// Nothing the compiler emits changes between this file and the React one — `Html.div attrs kids` is
// the same call either way. What differs is only what that call builds: real Mithril vnodes here, so
// Mithril's own diff, keys and lifecycle hooks work normally.
//
// `Html.map` is the one thing a vnode library makes awkward: by the time `map f child` runs, `child`
// has already been built and its handlers already decided what they dispatch. So each element keeps
// its message-mapping in a small mutable cell that its handlers read at event time, and `map` walks
// the subtree composing `f` into every cell it finds. That is the same rebuild-the-subtree cost the
// JavaScript backend's `Html.map` pays.

import m from "mithril";
import { List, toArray } from "./Kernel";
import { Attribute, Handler } from "./Html/Internal";

export type { Attribute };

export type Html<msg> = m.Vnode<any, any> | string;

export type Svg<msg> = Html<msg>;

/** The mapping applied to every message leaving one element, mutated in place by `map`. */
type Mapper = { fn: (msg: any) => any };

const MAPPER = "_elmMapper";

let dispatch: (msg: any) => void = () => {};

/** Called once by the `Browser` runtime, before the first render. */
export function setDispatch(f: (msg: any) => void): void {
  dispatch = f;
}

/** Attribute names Mithril or the DOM spells differently from Elm. */
const ATTR_NAMES: Record<string, string> = {
  readonly: "readOnly",
  tabindex: "tabindex",
};

const EVENT_NAMES: Record<string, string> = {
  input: "oninput",
  check: "onchange",
};

function eventName(name: string): string {
  return EVENT_NAMES[name] ?? "on" + name;
}

function listener(handler: Handler<any>, mapper: Mapper) {
  return (e: any) => {
    if (handler.stopPropagation) {
      e.stopPropagation();
    }
    if (handler.preventDefault) {
      e.preventDefault();
    }
    const msg = handler.run(e);
    if (msg !== null) {
      dispatch(mapper.fn(msg));
    }
  };
}

function toProps<msg>(attrs: ReadonlyArray<Attribute<msg>>, mapper: Mapper): Record<string, unknown> {
  const props: Record<string, unknown> = {};
  let style: Record<string, string> | null = null;
  for (const a of attrs) {
    switch (a.$) {
      case "attr":
      case "prop":
        props[ATTR_NAMES[a.name] ?? a.name] = a.value;
        break;
      case "style":
        style = style ?? {};
        style[a.name] = a.value;
        break;
      case "event":
        props[eventName(a.name)] = listener(a.handler, mapper);
        break;
    }
  }
  if (style !== null) {
    props.style = style;
  }
  return props;
}

export type NodeFn = <msg>(attrs: List<Attribute<msg>>) => (kids: List<Html<msg>>) => Html<msg>;

export function node(tag: string): NodeFn {
  return <msg>(attrs: List<Attribute<msg>>) =>
    (kids: List<Html<msg>>): Html<msg> => {
      const mapper: Mapper = { fn: (x) => x };
      const vnode = m(tag, toProps(toArray(attrs), mapper), toArray(kids));
      (vnode as any)[MAPPER] = mapper;
      return vnode;
    };
}

export function text(s: string): Html<never> {
  return s;
}

export function map<a, b>(f: (a: a) => b): (child: Html<a>) => Html<b> {
  return (child) => {
    compose(child, f);
    return child as Html<b>;
  };
}

/** Composes `f` into every mapper in the subtree: the inner mapping runs first, then this one. */
function compose(vnode: unknown, f: (msg: any) => any): void {
  if (vnode === null || typeof vnode !== "object") {
    return;
  }
  if (Array.isArray(vnode)) {
    for (const child of vnode) {
      compose(child, f);
    }
    return;
  }
  const mapper = (vnode as any)[MAPPER] as Mapper | undefined;
  if (mapper !== undefined) {
    const inner = mapper.fn;
    mapper.fn = (msg) => f(inner(msg));
  }
  compose((vnode as any).children, f);
}

export function fragment<msg>(kids: List<Html<msg>>): Html<msg> {
  return m.fragment({}, toArray(kids));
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

export const main_ = node("main");
export const var_ = node("var");
export const object_ = node("object");
