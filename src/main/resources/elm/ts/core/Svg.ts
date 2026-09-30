// Elm's `Svg`.
//
// In Elm `type alias Svg msg = Html msg`, so these are Html nodes with SVG tag names — which means
// this module is framework-neutral even though it builds view nodes: it goes through `./Html`, and
// which `Html` that is depends on the target the project was generated for.

import { Html, map as htmlMap, node, NodeFn, text as htmlText } from "./Html";

export type Svg<msg> = Html<msg>;

/** A text node, not the `<text>` element — that one is `text_`, as in Elm. */
export const text = htmlText;

export const map = htmlMap;

export { node };

const SVG_TAGS = [
  "svg", "foreignObject", "circle", "ellipse", "image", "line", "path", "polygon", "polyline",
  "rect", "use", "a", "defs", "g", "marker", "mask", "pattern", "symbol", "clipPath", "cursor",
  "view", "desc", "metadata", "title", "linearGradient", "radialGradient", "stop", "textPath",
  "tref", "tspan", "altGlyph", "altGlyphDef", "altGlyphItem", "glyph", "glyphRef", "font",
  "animate", "animateColor", "animateMotion", "animateTransform", "mpath", "feBlend",
  "feColorMatrix", "feComponentTransfer", "feComposite", "feConvolveMatrix", "feDiffuseLighting",
  "feDisplacementMap", "feFlood", "feFuncA", "feFuncB", "feFuncG", "feFuncR", "feGaussianBlur",
  "feImage", "feMerge", "feMergeNode", "feMorphology", "feOffset", "feSpecularLighting", "feTile",
  "feTurbulence", "feDistantLight", "fePointLight", "feSpotLight",
] as const;

type SvgTag = (typeof SVG_TAGS)[number];

export const {
  svg, foreignObject, circle, ellipse, image, line, path, polygon, polyline, rect, use, a, defs, g,
  marker, mask, pattern, symbol, clipPath, cursor, view, desc, metadata, title, linearGradient,
  radialGradient, stop, textPath, tref, tspan, altGlyph, altGlyphDef, altGlyphItem, glyph, glyphRef,
  font, animate, animateColor, animateMotion, animateTransform, mpath, feBlend, feColorMatrix,
  feComponentTransfer, feComposite, feConvolveMatrix, feDiffuseLighting, feDisplacementMap, feFlood,
  feFuncA, feFuncB, feFuncG, feFuncR, feGaussianBlur, feImage, feMerge, feMergeNode, feMorphology,
  feOffset, feSpecularLighting, feTile, feTurbulence, feDistantLight, fePointLight, feSpotLight,
} = Object.fromEntries(SVG_TAGS.map((t) => [t, node(t)])) as Record<SvgTag, NodeFn>;

// Tags whose Elm name differs, either to dodge a keyword or because the element name is taken.
export const text_ = node("text");
export const switch_ = node("switch");
export const set_ = node("set");
export const filter_ = node("filter");
export const style_ = node("style");
export const colorProfile = node("color-profile");
