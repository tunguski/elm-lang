// Elm's `Maybe`.

import { c0, c1, Maybe } from "./Kernel";

export type { Maybe };

export function withDefault<a>(fallback: a): (m: Maybe<a>) => a {
  return (m) => (m.$ === "Just" ? m._[0] : fallback);
}

export function map<a, b>(f: (x: a) => b): (m: Maybe<a>) => Maybe<b> {
  return (m) => (m.$ === "Just" ? c1("Just", f(m._[0])) : c0("Nothing"));
}

export function andThen<a, b>(f: (x: a) => Maybe<b>): (m: Maybe<a>) => Maybe<b> {
  return (m) => (m.$ === "Just" ? f(m._[0]) : c0("Nothing"));
}

export function map2<a, b, r>(
  f: (x: a) => (y: b) => r,
): (m: Maybe<a>) => (n: Maybe<b>) => Maybe<r> {
  return (m) => (n) =>
    m.$ === "Just" && n.$ === "Just" ? c1("Just", f(m._[0])(n._[0])) : c0("Nothing");
}

export function map3<a, b, c, r>(
  f: (x: a) => (y: b) => (z: c) => r,
): (m: Maybe<a>) => (n: Maybe<b>) => (o: Maybe<c>) => Maybe<r> {
  return (m) => (n) => (o) =>
    m.$ === "Just" && n.$ === "Just" && o.$ === "Just"
      ? c1("Just", f(m._[0])(n._[0])(o._[0]))
      : c0("Nothing");
}

export function map4<a, b, c, d, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => r,
): (m: Maybe<a>) => (n: Maybe<b>) => (o: Maybe<c>) => (p: Maybe<d>) => Maybe<r> {
  return (m) => (n) => (o) => (p) =>
    m.$ === "Just" && n.$ === "Just" && o.$ === "Just" && p.$ === "Just"
      ? c1("Just", f(m._[0])(n._[0])(o._[0])(p._[0]))
      : c0("Nothing");
}

export function map5<a, b, c, d, e, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => (v: e) => r,
): (m: Maybe<a>) => (n: Maybe<b>) => (o: Maybe<c>) => (p: Maybe<d>) => (q: Maybe<e>) => Maybe<r> {
  return (m) => (n) => (o) => (p) => (q) =>
    m.$ === "Just" && n.$ === "Just" && o.$ === "Just" && p.$ === "Just" && q.$ === "Just"
      ? c1("Just", f(m._[0])(n._[0])(o._[0])(p._[0])(q._[0]))
      : c0("Nothing");
}
