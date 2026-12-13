// Elm's `Set`. A sorted array, so `toList` and `foldl` come out in order.
//
// The exported type is named `Set`, which shadows JavaScript's own `Set` inside this file — hence
// the `Set_` spelling the kernel uses internally.

import { cmp, list, List, Set_, setFind, setFromArray, setInsert, toArray, Tuple2, tuple2 } from "./Kernel";

export type Set<a> = Set_<a>;

export const empty: Set<never> = { $: "Set", a: [] };

export function singleton<a>(x: a): Set<a> {
  return { $: "Set", a: [x] };
}

export function insert<a>(x: a): (s: Set<a>) => Set<a> {
  return (s) => setInsert(s, x);
}

export function remove<a>(x: a): (s: Set<a>) => Set<a> {
  return (s) => {
    const i = setFind(s.a, x);
    if (i < 0) {
      return s;
    }
    const a = s.a.slice();
    a.splice(i, 1);
    return { $: "Set", a };
  };
}

export function member<a>(x: a): (s: Set<a>) => boolean {
  return (s) => setFind(s.a, x) >= 0;
}

export function size<a>(s: Set<a>): number {
  return s.a.length;
}

export function isEmpty<a>(s: Set<a>): boolean {
  return s.a.length === 0;
}

export function toList<a>(s: Set<a>): List<a> {
  return list(s.a.slice());
}

export function fromList<a>(xs: List<a>): Set<a> {
  return setFromArray(toArray(xs));
}

export function filter<a>(f: (x: a) => boolean): (s: Set<a>) => Set<a> {
  return (s) => ({ $: "Set", a: s.a.filter(f) });
}

export function map<a, b>(f: (x: a) => b): (s: Set<a>) => Set<b> {
  return (s) => setFromArray(s.a.map(f));
}

export function foldl<a, b>(f: (x: a) => (acc: b) => b): (init: b) => (s: Set<a>) => b {
  return (init) => (s) => {
    let acc = init;
    for (const x of s.a) {
      acc = f(x)(acc);
    }
    return acc;
  };
}

export function foldr<a, b>(f: (x: a) => (acc: b) => b): (init: b) => (s: Set<a>) => b {
  return (init) => (s) => {
    let acc = init;
    for (let i = s.a.length - 1; i >= 0; i--) {
      acc = f(s.a[i])(acc);
    }
    return acc;
  };
}

export function partition<a>(f: (x: a) => boolean): (s: Set<a>) => Tuple2<Set<a>, Set<a>> {
  return (s) => {
    const yes: a[] = [];
    const no: a[] = [];
    for (const x of s.a) {
      (f(x) ? yes : no).push(x);
    }
    return tuple2({ $: "Set", a: yes }, { $: "Set", a: no });
  };
}

export function union<a>(left: Set<a>): (right: Set<a>) => Set<a> {
  return (right) => {
    const L = left.a;
    const R = right.a;
    if (L.length === 0) return right;
    if (R.length === 0) return left;
    const out: a[] = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i], R[j]);
      if (c < 0) out.push(L[i++]);
      else if (c > 0) out.push(R[j++]);
      else {
        out.push(L[i++]);
        j++;
      }
    }
    while (i < L.length) out.push(L[i++]);
    while (j < R.length) out.push(R[j++]);
    return { $: "Set", a: out };
  };
}

export function intersect<a>(left: Set<a>): (right: Set<a>) => Set<a> {
  return (right) => {
    const L = left.a;
    const R = right.a;
    const out: a[] = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i], R[j]);
      if (c < 0) i++;
      else if (c > 0) j++;
      else {
        out.push(L[i++]);
        j++;
      }
    }
    return { $: "Set", a: out };
  };
}

export function diff<a>(left: Set<a>): (right: Set<a>) => Set<a> {
  return (right) => {
    const L = left.a;
    const R = right.a;
    const out: a[] = [];
    let i = 0;
    let j = 0;
    while (i < L.length && j < R.length) {
      const c = cmp(L[i], R[j]);
      if (c < 0) out.push(L[i++]);
      else if (c > 0) j++;
      else {
        i++;
        j++;
      }
    }
    while (i < L.length) out.push(L[i++]);
    return { $: "Set", a: out };
  };
}
