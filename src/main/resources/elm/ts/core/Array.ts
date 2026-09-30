// Elm's `Array`.
//
// The exported type is named `Array`, which shadows JavaScript's own `Array` inside this file, so
// nothing here writes `Array<T>` in type position — the kernel's `Arr` and `T[]` are used instead.

import { Arr, c0, c1, list, List, Maybe, toArray, Tuple2, tuple2 } from "./Kernel";

export type Array<a> = Arr<a>;

export const empty: Arr<never> = { $: "Array", a: [] };

export function isEmpty<a>(arr: Arr<a>): boolean {
  return arr.a.length === 0;
}

export function length<a>(arr: Arr<a>): number {
  return arr.a.length;
}

export function repeat(n: number): <a>(x: a) => Arr<a> {
  return <a>(x: a) => {
    const a: a[] = [];
    for (let i = 0; i < n; i++) {
      a.push(x);
    }
    return { $: "Array", a };
  };
}

export function initialize(n: number): <a>(f: (i: number) => a) => Arr<a> {
  return <a>(f: (i: number) => a) => {
    const a: a[] = [];
    for (let i = 0; i < n; i++) {
      a.push(f(i));
    }
    return { $: "Array", a };
  };
}

export function fromList<a>(xs: List<a>): Arr<a> {
  return { $: "Array", a: toArray(xs) };
}

export function toList<a>(arr: Arr<a>): List<a> {
  return list(arr.a.slice());
}

export function push<a>(x: a): (arr: Arr<a>) => Arr<a> {
  return (arr) => ({ $: "Array", a: arr.a.concat([x]) });
}

export function get(i: number): <a>(arr: Arr<a>) => Maybe<a> {
  return <a>(arr: Arr<a>) => (i >= 0 && i < arr.a.length ? c1("Just", arr.a[i]) : c0("Nothing"));
}

export function set(i: number): <a>(x: a) => (arr: Arr<a>) => Arr<a> {
  return <a>(x: a) => (arr: Arr<a>) => {
    if (i < 0 || i >= arr.a.length) {
      return arr;
    }
    const a = arr.a.slice();
    a[i] = x;
    return { $: "Array", a };
  };
}

export function append<a>(left: Arr<a>): (right: Arr<a>) => Arr<a> {
  return (right) => ({ $: "Array", a: left.a.concat(right.a) });
}

export function map<a, b>(f: (x: a) => b): (arr: Arr<a>) => Arr<b> {
  return (arr) => ({ $: "Array", a: arr.a.map((x) => f(x)) });
}

export function indexedMap<a, b>(f: (i: number) => (x: a) => b): (arr: Arr<a>) => Arr<b> {
  return (arr) => ({ $: "Array", a: arr.a.map((x, i) => f(i)(x)) });
}

export function filter<a>(f: (x: a) => boolean): (arr: Arr<a>) => Arr<a> {
  return (arr) => ({ $: "Array", a: arr.a.filter((x) => f(x)) });
}

export function foldl<a, b>(f: (x: a) => (acc: b) => b): (init: b) => (arr: Arr<a>) => b {
  return (init) => (arr) => {
    let acc = init;
    for (const x of arr.a) {
      acc = f(x)(acc);
    }
    return acc;
  };
}

export function foldr<a, b>(f: (x: a) => (acc: b) => b): (init: b) => (arr: Arr<a>) => b {
  return (init) => (arr) => {
    let acc = init;
    for (let i = arr.a.length - 1; i >= 0; i--) {
      acc = f(arr.a[i])(acc);
    }
    return acc;
  };
}

/** Negative indices count from the end, as in Elm. */
export function slice(from: number): (to: number) => <a>(arr: Arr<a>) => Arr<a> {
  return (to) => <a>(arr: Arr<a>) => {
    const n = arr.a.length;
    const start = from < 0 ? Math.max(n + from, 0) : Math.min(from, n);
    const end = to < 0 ? Math.max(n + to, 0) : Math.min(to, n);
    return { $: "Array", a: end > start ? arr.a.slice(start, end) : [] };
  };
}

export function toIndexedList<a>(arr: Arr<a>): List<Tuple2<number, a>> {
  return list(arr.a.map((x, i) => tuple2(i, x)));
}
