// Elm's `Dict`.
//
// A sorted array of key/value pairs, as in the JavaScript backend's kernel: `toList`, `keys` and
// `foldl` come out in key order, which is what Elm guarantees and what the interpreter does.
//
// Where a type variable is first determined by a *later* curried argument, it is bound on that
// argument's arrow rather than on the function — `insert(k)` cannot yet know the value type, and a
// signature that claimed otherwise would fix it to `unknown` at the first application.

import {
  c0,
  c1,
  cmp,
  Dict,
  dictFind,
  dictFromArray,
  dictInsert,
  list,
  List,
  Maybe,
  toArray,
  Tuple2,
  tuple2,
} from "./Kernel";

export type { Dict };

export const empty: Dict<never, never> = { $: "Dict", a: [] };

export function singleton<k>(key: k): <v>(value: v) => Dict<k, v> {
  return <v>(value: v) => ({ $: "Dict", a: [[key, value]] }) as Dict<k, v>;
}

export function insert<k>(key: k): <v>(value: v) => (d: Dict<k, v>) => Dict<k, v> {
  return <v>(value: v) =>
    (d: Dict<k, v>) =>
      dictInsert(d, key, value);
}

export function get<k>(key: k): <v>(d: Dict<k, v>) => Maybe<v> {
  return <v>(d: Dict<k, v>) => {
    const i = dictFind(d.a, key);
    return i >= 0 ? c1("Just", d.a[i][1]) : c0("Nothing");
  };
}

export function remove<k>(key: k): <v>(d: Dict<k, v>) => Dict<k, v> {
  return <v>(d: Dict<k, v>) => {
    const i = dictFind(d.a, key);
    if (i < 0) {
      return d;
    }
    const a = d.a.slice();
    a.splice(i, 1);
    return { $: "Dict", a };
  };
}

export function member<k>(key: k): <v>(d: Dict<k, v>) => boolean {
  return <v>(d: Dict<k, v>) => dictFind(d.a, key) >= 0;
}

export function size<k, v>(d: Dict<k, v>): number {
  return d.a.length;
}

export function isEmpty<k, v>(d: Dict<k, v>): boolean {
  return d.a.length === 0;
}

export function keys<k, v>(d: Dict<k, v>): List<k> {
  return list(d.a.map((e) => e[0]));
}

export function values<k, v>(d: Dict<k, v>): List<v> {
  return list(d.a.map((e) => e[1]));
}

export function toList<k, v>(d: Dict<k, v>): List<Tuple2<k, v>> {
  return list(d.a.map((e) => tuple2(e[0], e[1])));
}

export function fromList<k, v>(pairs: List<Tuple2<k, v>>): Dict<k, v> {
  const arr: Array<[k, v]> = [];
  for (let cur = pairs; cur.$ === "::"; cur = cur.b) {
    arr.push([cur.a.vs[0], cur.a.vs[1]]);
  }
  return dictFromArray(arr);
}

export function map<k, a, b>(f: (k: k) => (v: a) => b): (d: Dict<k, a>) => Dict<k, b> {
  return (d) => ({ $: "Dict", a: d.a.map((e) => [e[0], f(e[0])(e[1])] as [k, b]) });
}

export function filter<k, v>(f: (k: k) => (v: v) => boolean): (d: Dict<k, v>) => Dict<k, v> {
  return (d) => ({ $: "Dict", a: d.a.filter((e) => f(e[0])(e[1])) });
}

export function foldl<k, v, b>(
  f: (k: k) => (v: v) => (acc: b) => b,
): (init: b) => (d: Dict<k, v>) => b {
  return (init) => (d) => {
    let acc = init;
    for (const e of d.a) {
      acc = f(e[0])(e[1])(acc);
    }
    return acc;
  };
}

export function foldr<k, v, b>(
  f: (k: k) => (v: v) => (acc: b) => b,
): (init: b) => (d: Dict<k, v>) => b {
  return (init) => (d) => {
    let acc = init;
    for (let i = d.a.length - 1; i >= 0; i--) {
      acc = f(d.a[i][0])(d.a[i][1])(acc);
    }
    return acc;
  };
}

export function union<k, v>(left: Dict<k, v>): (right: Dict<k, v>) => Dict<k, v> {
  // Elm's `union` is left-biased: O(N + M) two-pointer merge over sorted arrays.
  return (right) => {
    const L = left.a;
    const R = right.a;
    if (L.length === 0) return right;
    if (R.length === 0) return left;
    const out: Array<[k, v]> = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i][0], R[j][0]);
      if (c < 0) {
        out.push(L[i++]);
      } else if (c > 0) {
        out.push(R[j++]);
      } else {
        out.push(L[i++]);
        j++;
      }
    }
    while (i < L.length) out.push(L[i++]);
    while (j < R.length) out.push(R[j++]);
    return { $: "Dict", a: out };
  };
}

export function intersect<k, v>(left: Dict<k, v>): (right: Dict<k, v>) => Dict<k, v> {
  return (right) => {
    const L = left.a;
    const R = right.a;
    const out: Array<[k, v]> = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i][0], R[j][0]);
      if (c < 0) i++;
      else if (c > 0) j++;
      else {
        out.push(L[i++]);
        j++;
      }
    }
    return { $: "Dict", a: out };
  };
}

export function diff<k, a>(left: Dict<k, a>): <b>(right: Dict<k, b>) => Dict<k, a> {
  return <b>(right: Dict<k, b>) => {
    const L = left.a;
    const R = right.a;
    const out: Array<[k, a]> = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i][0], R[j][0]);
      if (c < 0) out.push(L[i++]);
      else if (c > 0) j++;
      else {
        i++;
        j++;
      }
    }
    while (i < L.length) out.push(L[i++]);
    return { $: "Dict", a: out };
  };
}

export function update<k>(
  key: k,
): <v>(f: (m: Maybe<v>) => Maybe<v>) => (d: Dict<k, v>) => Dict<k, v> {
  return <v>(f: (m: Maybe<v>) => Maybe<v>) =>
    (d: Dict<k, v>) => {
      const i = dictFind(d.a, key);
      const current: Maybe<v> = i >= 0 ? c1("Just", d.a[i][1]) : c0("Nothing");
      const next = f(current);
      if (next.$ === "Just") {
        return dictInsert(d, key, next._[0]);
      }
      if (i < 0) {
        return d;
      }
      const a = d.a.slice();
      a.splice(i, 1);
      return { $: "Dict", a };
    };
}

export function partition<k, v>(
  f: (k: k) => (v: v) => boolean,
): (d: Dict<k, v>) => Tuple2<Dict<k, v>, Dict<k, v>> {
  return (d) => {
    const yes: Array<[k, v]> = [];
    const no: Array<[k, v]> = [];
    for (const e of d.a) {
      (f(e[0])(e[1]) ? yes : no).push(e);
    }
    return tuple2({ $: "Dict", a: yes }, { $: "Dict", a: no });
  };
}

/** A merge that walks both dictionaries in key order, exactly once each. */
export function merge<k, a, r>(
  onLeft: (k: k) => (a: a) => (acc: r) => r,
): <b>(
  onBoth: (k: k) => (a: a) => (b: b) => (acc: r) => r,
) => (
  onRight: (k: k) => (b: b) => (acc: r) => r,
) => (left: Dict<k, a>) => (right: Dict<k, b>) => (init: r) => r {
  return <b>(onBoth: (k: k) => (a: a) => (b: b) => (acc: r) => r) =>
    (onRight: (k: k) => (b: b) => (acc: r) => r) =>
    (left: Dict<k, a>) =>
    (right: Dict<k, b>) =>
    (init: r) => {
      const L = left.a;
      const R = right.a;
      let acc = init;
      let i = 0;
      let j = 0;
      while (i < L.length && j < R.length) {
        const c = cmp(L[i][0], R[j][0]);
        if (c < 0) {
          acc = onLeft(L[i][0])(L[i][1])(acc);
          i++;
        } else if (c > 0) {
          acc = onRight(R[j][0])(R[j][1])(acc);
          j++;
        } else {
          acc = onBoth(L[i][0])(L[i][1])(R[j][1])(acc);
          i++;
          j++;
        }
      }
      for (; i < L.length; i++) {
        acc = onLeft(L[i][0])(L[i][1])(acc);
      }
      for (; j < R.length; j++) {
        acc = onRight(R[j][0])(R[j][1])(acc);
      }
      return acc;
    };
}
