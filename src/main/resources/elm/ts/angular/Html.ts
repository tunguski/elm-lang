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
