// Elm's `Tuple`.

import { Tuple2, tuple2 } from "./Kernel";

export function pair<a, b>(a: a): (b: b) => Tuple2<a, b> {
  return (b) => tuple2(a, b);
}

export function first<a, b>(t: Tuple2<a, b>): a {
  return t.vs[0];
}

export function second<a, b>(t: Tuple2<a, b>): b {
  return t.vs[1];
}

export function mapFirst<a, b, x>(f: (a: a) => x): (t: Tuple2<a, b>) => Tuple2<x, b> {
  return (t) => tuple2(f(t.vs[0]), t.vs[1]);
}

export function mapSecond<a, b, y>(f: (b: b) => y): (t: Tuple2<a, b>) => Tuple2<a, y> {
  return (t) => tuple2(t.vs[0], f(t.vs[1]));
}

export function mapBoth<a, b, x, y>(
  f: (a: a) => x,
): (g: (b: b) => y) => (t: Tuple2<a, b>) => Tuple2<x, y> {
  return (g) => (t) => tuple2(f(t.vs[0]), g(t.vs[1]));
}
