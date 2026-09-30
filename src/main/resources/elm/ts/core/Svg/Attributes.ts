// Elm's `Svg.Attributes`.
//
// SVG attribute names are hyphenated (`stroke-width`) where the Elm name is camel-cased
// (`strokeWidth`), so the mapping below is the same elmName-to-attribute table the interpreter and
// the JavaScript runtime keep — see `SvgAttributeParityTest`.

import { Attribute, attr } from "../Html/Internal";

export type { Attribute };

const s =
  (name: string) =>
  <msg>(value: string): Attribute<msg> =>
    attr(name, value);

export const width = s("width");
export const height = s("height");
export const viewBox = s("viewBox");
export const preserveAspectRatio = s("preserveAspectRatio");
export const cx = s("cx");
export const cy = s("cy");
export const r = s("r");
export const x = s("x");
export const y = s("y");
export const x1 = s("x1");
export const y1 = s("y1");
export const x2 = s("x2");
export const y2 = s("y2");
export const rx = s("rx");
export const ry = s("ry");
export const fill = s("fill");
export const stroke = s("stroke");
export const strokeWidth = s("stroke-width");
export const points = s("points");
export const d = s("d");
export const transform = s("transform");
export const opacity = s("opacity");
export const fillOpacity = s("fill-opacity");
export const strokeLinecap = s("stroke-linecap");
export const strokeLinejoin = s("stroke-linejoin");
export const strokeOpacity = s("stroke-opacity");
export const strokeDasharray = s("stroke-dasharray");
export const fontSize = s("font-size");
export const textAnchor = s("text-anchor");
export const fontFamily = s("font-family");
export const xlinkHref = s("xlink:href");
export const dominantBaseline = s("dominant-baseline");
export const id = s("id");
export const class_ = s("class");
export const offset = s("offset");
export const stopColor = s("stop-color");
export const stopOpacity = s("stop-opacity");
export const gradientUnits = s("gradientUnits");
export const gradientTransform = s("gradientTransform");
export const spreadMethod = s("spreadMethod");
export const fx = s("fx");
export const fy = s("fy");
export const fr = s("fr");
