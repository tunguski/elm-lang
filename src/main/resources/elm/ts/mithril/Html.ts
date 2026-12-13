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

// Individual /*#__PURE__*/ exports so bundlers can tree-shake unused HTML tags.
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

export const main_: NodeFn = /*#__PURE__*/ node("main");
export const var_: NodeFn = /*#__PURE__*/ node("var");
export const object_: NodeFn = /*#__PURE__*/ node("object");
