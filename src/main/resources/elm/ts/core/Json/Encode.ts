// Elm's `Json.Encode`.
//
// A `Value` is just the JavaScript value JSON.stringify would accept, so encoding is mostly
// structural conversion out of Elm's own representations.

import { Arr, Dict, List, Set_, toArray, Tuple2 } from "../Kernel";

/** An encoded JSON value. */
export type Value = unknown;

export const null_: Value = null;

export { null_ as null };

export function int(n: number): Value {
  return Math.trunc(n);
}

export function float(n: number): Value {
  return n;
}

export function string(s: string): Value {
  return s;
}

export function bool(b: boolean): Value {
  return b;
}

export function list<a>(f: (x: a) => Value): (xs: List<a>) => Value {
  return (xs) => toArray(xs).map(f);
}

export function array<a>(f: (x: a) => Value): (arr: Arr<a>) => Value {
  return (arr) => arr.a.map(f);
}

export function set<a>(f: (x: a) => Value): (s: Set_<a>) => Value {
  return (s) => s.a.map(f);
}

export function object(pairs: List<Tuple2<string, Value>>): Value {
  const out: Record<string, Value> = {};
  for (const p of toArray(pairs)) {
    out[p.vs[0]] = p.vs[1];
  }
  return out;
}

export function dict<k, v>(
  toKey: (k: k) => string,
): (toValue: (v: v) => Value) => (d: Dict<k, v>) => Value {
  return (toValue) => (d) => {
    const out: Record<string, Value> = {};
    for (const e of d.a) {
      out[toKey(e[0])] = toValue(e[1]);
    }
    return out;
  };
}

/** `encode indent value` — an indent of 0 produces the compact form, as in Elm. */
export function encode(indent: number): (value: Value) => string {
  return (value) => JSON.stringify(value, null, indent === 0 ? undefined : indent) ?? "null";
}
