// Elm's `Html`, for the Angular target.
//
// Angular differs from React and Mithril in a way that matters here: it has no hyperscript. Its
// templates are compiled ahead of time from template *source*, and an Elm `view` is an arbitrary
// function, so there is no template to compile. Rather than pretend otherwise, this target builds
// the framework-neutral vnode tree from `Vdom` and lets an Angular component patch the DOM from it
// (see `Browser.ts`). Angular still owns the application shell — bootstrapping, DI, routing, and any
// hand-written components around the Elm-derived view.
//
// Everything the compiler emits is unchanged; only what `Html.div` builds differs.

import { List, toArray } from "./Kernel";
import { Attribute } from "./Html/Internal";
import { elem, mapSubtree, textNode, VNode } from "./Vdom";

export type { Attribute };

/**
 * A rendered node.
 *
 * The message type is phantom, as it is in the React and Mithril targets: an attribute list built
 * from `Html.Attributes.class "x"` alone gives TypeScript nothing to infer the message type from,
 * so keeping it real would make every view fail to type-check on an inferred `unknown`. Nothing is
 * lost — the Elm source was type-checked before any of this was generated.
 */
export type Html<msg> = VNode<any>;

export type Svg<msg> = Html<msg>;

export type NodeFn = <msg>(attrs: List<Attribute<msg>>) => (kids: List<Html<msg>>) => Html<msg>;

export function node(tag: string): NodeFn {
  return <msg>(attrs: List<Attribute<msg>>) =>
    (kids: List<Html<msg>>): Html<msg> =>
      elem(tag, toArray(attrs), toArray(kids));
}

export function text(s: string): Html<never> {
  return textNode(s);
}

export function map<a, b>(f: (a: a) => b): (child: Html<a>) => Html<b> {
  return (child) => mapSubtree(child, f);
}

export function fragment<msg>(kids: List<Html<msg>>): Html<msg> {
  // There is no fragment in a patched DOM, so a transparent wrapper stands in for one.
  return elem("span", [], toArray(kids));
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
