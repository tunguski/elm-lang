// Elm's `List`. The representation is the kernel's nil/cons cells, so `::` stays O(1) and shares
// structure exactly as Elm does; the array round-trips below are internal to a single call.

import {
  c0,
  c1,
  cmp,
  cons,
  eq,
  list,
  Maybe,
  nil,
  Order,
  ordToInt,
  toArray,
  Tuple2,
  Tuple3,
  tuple2,
  tuple3,
  List,
} from "./Kernel";

export type { List };

export function singleton<a>(x: a): List<a> {
  return cons(x, nil);
}

export function isEmpty<a>(xs: List<a>): boolean {
  return xs.$ === "[]";
}

export function length<a>(xs: List<a>): number {
  let n = 0;
  let cur = xs;
  while (cur.$ === "::") {
    n++;
    cur = cur.b;
  }
  return n;
}

export function reverse<a>(xs: List<a>): List<a> {
  let out: List<a> = nil;
  let cur = xs;
  while (cur.$ === "::") {
    out = cons(cur.a, out);
    cur = cur.b;
  }
  return out;
}

const NOTHING: Maybe<never> = c0("Nothing");

export function map<a, b>(f: (x: a) => b): (xs: List<a>) => List<b> {
  return (xs) => {
    const out: b[] = [];
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      out.push(f(cur.a));
    }
    return list(out);
  };
}

export function indexedMap<a, b>(f: (i: number) => (x: a) => b): (xs: List<a>) => List<b> {
  return (xs) => {
    const out: b[] = [];
    let i = 0;
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      out.push(f(i++)(cur.a));
    }
    return list(out);
  };
}

export function foldl<a, b>(f: (x: a) => (acc: b) => b): (acc: b) => (xs: List<a>) => b {
  return (init) => (xs) => {
    let acc = init;
    let cur = xs;
    while (cur.$ === "::") {
      acc = f(cur.a)(acc);
      cur = cur.b;
    }
    return acc;
  };
}

export function foldr<a, b>(f: (x: a) => (acc: b) => b): (acc: b) => (xs: List<a>) => b {
  return (init) => (xs) => {
    const arr = toArray(xs);
    let acc = init;
    for (let i = arr.length - 1; i >= 0; i--) {
      acc = f(arr[i])(acc);
    }
    return acc;
  };
}

export function filter<a>(f: (x: a) => boolean): (xs: List<a>) => List<a> {
  return (xs) => {
    const out: a[] = [];
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      if (f(cur.a)) {
        out.push(cur.a);
      }
    }
    return list(out);
  };
}

export function filterMap<a, b>(f: (x: a) => Maybe<b>): (xs: List<a>) => List<b> {
  return (xs) => {
    const out: b[] = [];
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      const m = f(cur.a);
      if (m.$ === "Just") {
        out.push(m._[0]);
      }
    }
    return list(out);
  };
}

export function append<a>(xs: List<a>): (ys: List<a>) => List<a> {
  return (ys) => {
    if (xs.$ === "[]") {
      return ys;
    }
    if (ys.$ === "[]") {
      return xs;
    }
    const arr = toArray(xs);
    let out = ys;
    for (let i = arr.length - 1; i >= 0; i--) {
      out = cons(arr[i], out);
    }
    return out;
  };
}

export function concat<a>(xss: List<List<a>>): List<a> {
  const out: a[] = [];
  for (let outer = xss; outer.$ === "::"; outer = outer.b) {
    for (let inner = outer.a; inner.$ === "::"; inner = inner.b) {
      out.push(inner.a);
    }
  }
  return list(out);
}

export function concatMap<a, b>(f: (x: a) => List<b>): (xs: List<a>) => List<b> {
  return (xs) => {
    const out: b[] = [];
    for (let outer = xs; outer.$ === "::"; outer = outer.b) {
      for (let inner = f(outer.a); inner.$ === "::"; inner = inner.b) {
        out.push(inner.a);
      }
    }
    return list(out);
  };
}

export function head<a>(xs: List<a>): Maybe<a> {
  return xs.$ === "::" ? c1("Just", xs.a) : NOTHING;
}

export function tail<a>(xs: List<a>): Maybe<List<a>> {
  return xs.$ === "::" ? c1("Just", xs.b) : NOTHING;
}

export function take(n: number): <a>(xs: List<a>) => List<a> {
  return <a>(xs: List<a>) => {
    if (n <= 0 || xs.$ === "[]") {
      return nil;
    }
    const out: a[] = [];
    let cur = xs;
    for (let i = 0; i < n && cur.$ === "::"; i++) {
      out.push(cur.a);
      cur = cur.b;
    }
    return list(out);
  };
}

export function drop(n: number): <a>(xs: List<a>) => List<a> {
  return <a>(xs: List<a>) => {
    let cur = xs;
    for (let i = 0; i < n && cur.$ === "::"; i++) {
      cur = cur.b;
    }
    return cur;
  };
}

export function member<a>(x: a): (xs: List<a>) => boolean {
  return (xs) => {
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      if (eq(x, cur.a)) {
        return true;
      }
    }
    return false;
  };
}

export function all<a>(f: (x: a) => boolean): (xs: List<a>) => boolean {
  return (xs) => {
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      if (!f(cur.a)) {
        return false;
      }
    }
    return true;
  };
}

export function any<a>(f: (x: a) => boolean): (xs: List<a>) => boolean {
  return (xs) => {
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      if (f(cur.a)) {
        return true;
      }
    }
    return false;
  };
}

export function sum(xs: List<number>): number {
  let acc = 0;
  for (let cur = xs; cur.$ === "::"; cur = cur.b) {
    acc += cur.a;
  }
  return acc;
}

export function product(xs: List<number>): number {
  let acc = 1;
  for (let cur = xs; cur.$ === "::"; cur = cur.b) {
    acc *= cur.a;
  }
  return acc;
}

export function maximum<a>(xs: List<a>): Maybe<a> {
  if (xs.$ === "[]") {
    return NOTHING;
  }
  let best = xs.a;
  for (let cur = xs.b; cur.$ === "::"; cur = cur.b) {
    if (cmp(cur.a, best) > 0) {
      best = cur.a;
    }
  }
  return c1("Just", best);
}

export function minimum<a>(xs: List<a>): Maybe<a> {
  if (xs.$ === "[]") {
    return NOTHING;
  }
  let best = xs.a;
  for (let cur = xs.b; cur.$ === "::"; cur = cur.b) {
    if (cmp(cur.a, best) < 0) {
      best = cur.a;
    }
  }
  return c1("Just", best);
}

export function range(lo: number): (hi: number) => List<number> {
  return (hi) => {
    let out: List<number> = nil;
    for (let i = hi; i >= lo; i--) {
      out = cons(i, out);
    }
    return out;
  };
}

export function repeat(n: number): <a>(x: a) => List<a> {
  return <a>(x: a) => {
    let out: List<a> = nil;
    for (let i = 0; i < n; i++) {
      out = cons(x, out);
    }
    return out;
  };
}

export function intersperse<a>(sep: a): (xs: List<a>) => List<a> {
  return (xs) => {
    if (xs.$ === "[]") {
      return nil;
    }
    const out: a[] = [xs.a];
    for (let cur = xs.b; cur.$ === "::"; cur = cur.b) {
      out.push(sep, cur.a);
    }
    return list(out);
  };
}

export function partition<a>(f: (x: a) => boolean): (xs: List<a>) => Tuple2<List<a>, List<a>> {
  return (xs) => {
    const yes: a[] = [];
    const no: a[] = [];
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      (f(cur.a) ? yes : no).push(cur.a);
    }
    return tuple2(list(yes), list(no));
  };
}

export function unzip<a, b>(xs: List<Tuple2<a, b>>): Tuple2<List<a>, List<b>> {
  const as: a[] = [];
  const bs: b[] = [];
  for (let cur = xs; cur.$ === "::"; cur = cur.b) {
    as.push(cur.a.vs[0]);
    bs.push(cur.a.vs[1]);
  }
  return tuple2(list(as), list(bs));
}

export function unzip3<a, b, c>(xs: List<Tuple3<a, b, c>>): Tuple3<List<a>, List<b>, List<c>> {
  const as: a[] = [];
  const bs: b[] = [];
  const cs: c[] = [];
  for (let cur = xs; cur.$ === "::"; cur = cur.b) {
    as.push(cur.a.vs[0]);
    bs.push(cur.a.vs[1]);
    cs.push(cur.a.vs[2]);
  }
  return tuple3(list(as), list(bs), list(cs));
}

export function sort<a>(xs: List<a>): List<a> {
  return list(toArray(xs).sort(cmp));
}

export function sortBy<a, b>(f: (x: a) => b): (xs: List<a>) => List<a> {
  return (xs) => {
    const keyed: Array<[b, a]> = [];
    for (let cur = xs; cur.$ === "::"; cur = cur.b) {
      keyed.push([f(cur.a), cur.a]);
    }
    keyed.sort((p, q) => cmp(p[0], q[0]));
    let out: List<a> = nil;
    for (let i = keyed.length - 1; i >= 0; i--) {
      out = cons(keyed[i][1], out);
    }
    return out;
  };
}

export function sortWith<a>(f: (x: a) => (y: a) => Order): (xs: List<a>) => List<a> {
  return (xs) => list(toArray(xs).sort((p, q) => ordToInt(f(p)(q))));
}

export function map2<a, b, r>(f: (x: a) => (y: b) => r): (xs: List<a>) => (ys: List<b>) => List<r> {
  return (xs) => (ys) => {
    const out: r[] = [];
    for (let a = xs, b = ys; a.$ === "::" && b.$ === "::"; a = a.b, b = b.b) {
      out.push(f(a.a)(b.a));
    }
    return list(out);
  };
}

export function map3<a, b, c, r>(
  f: (x: a) => (y: b) => (z: c) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => List<r> {
  return (xs) => (ys) => (zs) => {
    const out: r[] = [];
    for (let a = xs, b = ys, c = zs; a.$ === "::" && b.$ === "::" && c.$ === "::"; a = a.b, b = b.b, c = c.b) {
      out.push(f(a.a)(b.a)(c.a));
    }
    return list(out);
  };
}

export function map4<a, b, c, d, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => (ws: List<d>) => List<r> {
  return (xs) => (ys) => (zs) => (ws) => {
    const out: r[] = [];
    for (
      let a = xs, b = ys, c = zs, d = ws;
      a.$ === "::" && b.$ === "::" && c.$ === "::" && d.$ === "::";
      a = a.b, b = b.b, c = c.b, d = d.b
    ) {
      out.push(f(a.a)(b.a)(c.a)(d.a));
    }
    return list(out);
  };
}

export function map5<a, b, c, d, e, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => (v: e) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => (ws: List<d>) => (vs: List<e>) => List<r> {
  return (xs) => (ys) => (zs) => (ws) => (vs) => {
    const out: r[] = [];
    for (
      let a = xs, b = ys, c = zs, d = ws, e = vs;
      a.$ === "::" && b.$ === "::" && c.$ === "::" && d.$ === "::" && e.$ === "::";
      a = a.b, b = b.b, c = c.b, d = d.b, e = e.b
    ) {
      out.push(f(a.a)(b.a)(c.a)(d.a)(e.a));
    }
    return list(out);
  };
}
