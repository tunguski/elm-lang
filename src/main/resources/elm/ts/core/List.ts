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

export function map<a, b>(f: (x: a) => b): (xs: List<a>) => List<b> {
  return (xs) => list(toArray(xs).map(f));
}

export function indexedMap<a, b>(f: (i: number) => (x: a) => b): (xs: List<a>) => List<b> {
  return (xs) => list(toArray(xs).map((x, i) => f(i)(x)));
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
  return (xs) => list(toArray(xs).filter(f));
}

export function filterMap<a, b>(f: (x: a) => Maybe<b>): (xs: List<a>) => List<b> {
  return (xs) => {
    const out: b[] = [];
    for (const x of toArray(xs)) {
      const m = f(x);
      if (m.$ === "Just") {
        out.push(m._[0]);
      }
    }
    return list(out);
  };
}

export function append<a>(xs: List<a>): (ys: List<a>) => List<a> {
  return (ys) => list(toArray(xs).concat(toArray(ys)));
}

export function concat<a>(xss: List<List<a>>): List<a> {
  const out: a[] = [];
  for (const xs of toArray(xss)) {
    out.push(...toArray(xs));
  }
  return list(out);
}

export function concatMap<a, b>(f: (x: a) => List<b>): (xs: List<a>) => List<b> {
  return (xs) => concat(map(f)(xs));
}

export function head<a>(xs: List<a>): Maybe<a> {
  return xs.$ === "::" ? c1("Just", xs.a) : c0("Nothing");
}

export function tail<a>(xs: List<a>): Maybe<List<a>> {
  return xs.$ === "::" ? c1("Just", xs.b) : c0("Nothing");
}

export function take(n: number): <a>(xs: List<a>) => List<a> {
  return <a>(xs: List<a>) => list(toArray(xs).slice(0, Math.max(n, 0)));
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
  return (xs) => toArray(xs).some((y) => eq(x, y));
}

export function all<a>(f: (x: a) => boolean): (xs: List<a>) => boolean {
  return (xs) => toArray(xs).every(f);
}

export function any<a>(f: (x: a) => boolean): (xs: List<a>) => boolean {
  return (xs) => toArray(xs).some(f);
}

export function sum(xs: List<number>): number {
  return toArray(xs).reduce((a, b) => a + b, 0);
}

export function product(xs: List<number>): number {
  return toArray(xs).reduce((a, b) => a * b, 1);
}

export function maximum<a>(xs: List<a>): Maybe<a> {
  const arr = toArray(xs);
  if (arr.length === 0) {
    return c0("Nothing");
  }
  return c1("Just", arr.reduce((a, b) => (cmp(a, b) >= 0 ? a : b)));
}

export function minimum<a>(xs: List<a>): Maybe<a> {
  const arr = toArray(xs);
  if (arr.length === 0) {
    return c0("Nothing");
  }
  return c1("Just", arr.reduce((a, b) => (cmp(a, b) <= 0 ? a : b)));
}

export function range(lo: number): (hi: number) => List<number> {
  return (hi) => {
    const out: number[] = [];
    for (let i = lo; i <= hi; i++) {
      out.push(i);
    }
    return list(out);
  };
}

export function repeat(n: number): <a>(x: a) => List<a> {
  return <a>(x: a) => {
    const out: a[] = [];
    for (let i = 0; i < n; i++) {
      out.push(x);
    }
    return list(out);
  };
}

export function intersperse<a>(sep: a): (xs: List<a>) => List<a> {
  return (xs) => {
    const arr = toArray(xs);
    const out: a[] = [];
    arr.forEach((x, i) => {
      if (i > 0) {
        out.push(sep);
      }
      out.push(x);
    });
    return list(out);
  };
}

export function partition<a>(f: (x: a) => boolean): (xs: List<a>) => Tuple2<List<a>, List<a>> {
  return (xs) => {
    const yes: a[] = [];
    const no: a[] = [];
    for (const x of toArray(xs)) {
      (f(x) ? yes : no).push(x);
    }
    return tuple2(list(yes), list(no));
  };
}

export function unzip<a, b>(xs: List<Tuple2<a, b>>): Tuple2<List<a>, List<b>> {
  const as: a[] = [];
  const bs: b[] = [];
  for (const p of toArray(xs)) {
    as.push(p.vs[0]);
    bs.push(p.vs[1]);
  }
  return tuple2(list(as), list(bs));
}

export function unzip3<a, b, c>(xs: List<Tuple3<a, b, c>>): Tuple3<List<a>, List<b>, List<c>> {
  const as: a[] = [];
  const bs: b[] = [];
  const cs: c[] = [];
  for (const t of toArray(xs)) {
    as.push(t.vs[0]);
    bs.push(t.vs[1]);
    cs.push(t.vs[2]);
  }
  return tuple3(list(as), list(bs), list(cs));
}

export function sort<a>(xs: List<a>): List<a> {
  return list(toArray(xs).sort(cmp));
}

export function sortBy<a, b>(f: (x: a) => b): (xs: List<a>) => List<a> {
  return (xs) => list(toArray(xs).sort((p, q) => cmp(f(p), f(q))));
}

export function sortWith<a>(f: (x: a) => (y: a) => Order): (xs: List<a>) => List<a> {
  return (xs) => list(toArray(xs).sort((p, q) => ordToInt(f(p)(q))));
}

export function map2<a, b, r>(f: (x: a) => (y: b) => r): (xs: List<a>) => (ys: List<b>) => List<r> {
  return (xs) => (ys) => {
    const a = toArray(xs);
    const b = toArray(ys);
    const out: r[] = [];
    for (let i = 0; i < Math.min(a.length, b.length); i++) {
      out.push(f(a[i])(b[i]));
    }
    return list(out);
  };
}

export function map3<a, b, c, r>(
  f: (x: a) => (y: b) => (z: c) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => List<r> {
  return (xs) => (ys) => (zs) => {
    const a = toArray(xs);
    const b = toArray(ys);
    const c = toArray(zs);
    const out: r[] = [];
    for (let i = 0; i < Math.min(a.length, b.length, c.length); i++) {
      out.push(f(a[i])(b[i])(c[i]));
    }
    return list(out);
  };
}

export function map4<a, b, c, d, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => (ws: List<d>) => List<r> {
  return (xs) => (ys) => (zs) => (ws) => {
    const a = toArray(xs);
    const b = toArray(ys);
    const c = toArray(zs);
    const d = toArray(ws);
    const out: r[] = [];
    for (let i = 0; i < Math.min(a.length, b.length, c.length, d.length); i++) {
      out.push(f(a[i])(b[i])(c[i])(d[i]));
    }
    return list(out);
  };
}

export function map5<a, b, c, d, e, r>(
  f: (x: a) => (y: b) => (z: c) => (w: d) => (v: e) => r,
): (xs: List<a>) => (ys: List<b>) => (zs: List<c>) => (ws: List<d>) => (vs: List<e>) => List<r> {
  return (xs) => (ys) => (zs) => (ws) => (vs) => {
    const a = toArray(xs);
    const b = toArray(ys);
    const c = toArray(zs);
    const d = toArray(ws);
    const e = toArray(vs);
    const out: r[] = [];
    for (let i = 0; i < Math.min(a.length, b.length, c.length, d.length, e.length); i++) {
      out.push(f(a[i])(b[i])(c[i])(d[i])(e[i]));
    }
    return list(out);
  };
}
