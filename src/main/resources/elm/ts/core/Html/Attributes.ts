// Elm's `Html.Attributes`. Framework-neutral: these build data, which each target turns into props.
//
// Names that are TypeScript keywords are suffixed with `_`, exactly as the compiler renames them at
// call sites, so `Html.Attributes.class` in Elm reaches `class_` here.

import { List, toArray, Tuple2 } from "../Kernel";
import { Attribute, attr, prop, styleAttr } from "./Internal";

export type { Attribute };

const s =
  (name: string) =>
  <msg>(value: string): Attribute<msg> =>
    attr(name, value);

const b =
  (name: string) =>
  <msg>(value: boolean): Attribute<msg> =>
    prop(name, value);

// These take an Int in elm/html even though the DOM renders them as strings — `rows 5`, not
// `rows "5"` — so they convert rather than demanding a string.
const n =
  (name: string) =>
  <msg>(value: number): Attribute<msg> =>
    attr(name, String(value));

export const class_ = s("class");
export const id = s("id");
export const href = s("href");
export const src = s("src");
export const alt = s("alt");
export const title = s("title");
export const placeholder = s("placeholder");
export const value = s("value");
export const name = s("name");
export const type_ = s("type");
export const for_ = s("for");
export const rel = s("rel");
export const target = s("target");
export const min = s("min");
export const max = s("max");
export const step = s("step");
export const cols = n("cols");
export const rows = n("rows");
export const accept = s("accept");
export const action = s("action");
export const autocomplete = s("autocomplete");
export const method = s("method");
export const colspan = n("colspan");
export const rowspan = n("rowspan");
export const tabindex = n("tabindex");
export const width = n("width");
export const height = n("height");

export const disabled = b("disabled");
export const checked = b("checked");
export const selected = b("selected");
export const required = b("required");
export const autofocus = b("autofocus");
export const hidden = b("hidden");
export const multiple = b("multiple");
export const spellcheck = b("spellcheck");
export const readonly = b("readonly");

export function style<msg>(key: string): (value: string) => Attribute<msg> {
  return (v) => styleAttr(key, v);
}

export function attribute<msg>(key: string): (value: string) => Attribute<msg> {
  return (v) => attr(key, v);
}

export function property<msg>(key: string): (value: unknown) => Attribute<msg> {
  return (v) => prop(key, v);
}

/** A `class` attribute naming every class whose flag is True. */
export function classList<msg>(pairs: List<Tuple2<string, boolean>>): Attribute<msg> {
  const on: string[] = [];
  for (const p of toArray(pairs)) {
    if (p.vs[1]) {
      on.push(p.vs[0]);
    }
  }
  return attr("class", on.join(" "));
}
