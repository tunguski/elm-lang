// Elm's `Result`.

import { c0, c1, Maybe, Result } from "./Kernel";

export type { Result };

export function withDefault<e, a>(fallback: a): (r: Result<e, a>) => a {
  return (r) => (r.$ === "Ok" ? r._[0] : fallback);
}

export function map<e, a, b>(f: (x: a) => b): (r: Result<e, a>) => Result<e, b> {
  return (r) => (r.$ === "Ok" ? c1("Ok", f(r._[0])) : r);
}

export function mapError<e, f, a>(g: (x: e) => f): (r: Result<e, a>) => Result<f, a> {
  return (r) => (r.$ === "Err" ? c1("Err", g(r._[0])) : r);
}

export function andThen<e, a, b>(f: (x: a) => Result<e, b>): (r: Result<e, a>) => Result<e, b> {
  return (r) => (r.$ === "Ok" ? f(r._[0]) : r);
}

export function toMaybe<e, a>(r: Result<e, a>): Maybe<a> {
  return r.$ === "Ok" ? c1("Just", r._[0]) : c0("Nothing");
}

export function fromMaybe<e>(err: e): <a>(m: Maybe<a>) => Result<e, a> {
  return <a>(m: Maybe<a>) => (m.$ === "Just" ? c1("Ok", m._[0]) : c1("Err", err));
}

export function map2<e, a, b, r>(
  f: (x: a) => (y: b) => r,
): (p: Result<e, a>) => (q: Result<e, b>) => Result<e, r> {
  return (p) => (q) => (p.$ !== "Ok" ? p : q.$ !== "Ok" ? q : c1("Ok", f(p._[0])(q._[0])));
}

export function map3<e, a, b, c, r>(
  f: (x: a) => (y: b) => (z: c) => r,
): (p: Result<e, a>) => (q: Result<e, b>) => (s: Result<e, c>) => Result<e, r> {
  return (p) => (q) => (s) =>
    p.$ !== "Ok" ? p : q.$ !== "Ok" ? q : s.$ !== "Ok" ? s : c1("Ok", f(p._[0])(q._[0])(s._[0]));
}

export function map4<e, a, b, c, d, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => r,
): (p: Result<e, a>) => (q: Result<e, b>) => (s: Result<e, c>) => (t: Result<e, d>) => Result<e, r> {
  return (p) => (q) => (s) => (t) => {
    if (p.$ !== "Ok") {
      return p;
    }
    if (q.$ !== "Ok") {
      return q;
    }
    if (s.$ !== "Ok") {
      return s;
    }
    if (t.$ !== "Ok") {
      return t;
    }
    return c1("Ok", f(p._[0])(q._[0])(s._[0])(t._[0]));
  };
}

export function map5<e, a, b, c, d, g, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => (v: g) => r,
): (
  p: Result<e, a>,
) => (q: Result<e, b>) => (s: Result<e, c>) => (t: Result<e, d>) => (u: Result<e, g>) => Result<e, r> {
  return (p) => (q) => (s) => (t) => (u) => {
    if (p.$ !== "Ok") {
      return p;
    }
    if (q.$ !== "Ok") {
      return q;
    }
    if (s.$ !== "Ok") {
      return s;
    }
    if (t.$ !== "Ok") {
      return t;
    }
    if (u.$ !== "Ok") {
      return u;
    }
    return c1("Ok", f(p._[0])(q._[0])(s._[0])(t._[0])(u._[0]));
  };
}
