// Elm's `String`. Elm strings are JavaScript strings, and `Char` values carry a code point, so the
// conversions below are where the two representations meet.

import { c0, c1, Char, chr, list, List, Maybe, toArray, Tuple2, tuple2 } from "./Kernel";

export const isEmpty = (s: string): boolean => s.length === 0;

export const length = (s: string): number => s.length;

export const reverse = (s: string): string => Array.from(s).reverse().join("");

export const toUpper = (s: string): string => s.toUpperCase();

export const toLower = (s: string): string => s.toLowerCase();

export const trim = (s: string): string => s.trim();

export const trimLeft = (s: string): string => s.replace(/^\s+/, "");

export const trimRight = (s: string): string => s.replace(/\s+$/, "");

export const fromInt = (n: number): string => String(Math.trunc(n));

export const fromFloat = (n: number): string => String(n);

export const fromChar = (c: Char): string => String.fromCodePoint(c.c);

export function append(a: string): (b: string) => string {
  return (b) => a + b;
}

export function cons(c: Char): (s: string) => string {
  return (s) => String.fromCodePoint(c.c) + s;
}

export function uncons(s: string): Maybe<Tuple2<Char, string>> {
  if (s.length === 0) {
    return c0("Nothing");
  }
  const code = s.codePointAt(0)!;
  const width = code > 0xffff ? 2 : 1;
  return c1("Just", tuple2(chr(code), s.slice(width)));
}

export function concat(parts: List<string>): string {
  return toArray(parts).join("");
}

export function join(sep: string): (parts: List<string>) => string {
  return (parts) => toArray(parts).join(sep);
}

export function split(sep: string): (s: string) => List<string> {
  return (s) => list(s.split(sep));
}

export function words(s: string): List<string> {
  const t = s.trim();
  return list(t.length === 0 ? [] : t.split(/\s+/));
}

export function lines(s: string): List<string> {
  return list(s.split(/\r\n|\r|\n/));
}

export function left(n: number): (s: string) => string {
  return (s) => (n <= 0 ? "" : s.slice(0, n));
}

export function right(n: number): (s: string) => string {
  return (s) => (n <= 0 ? "" : s.slice(Math.max(s.length - n, 0)));
}

export function dropLeft(n: number): (s: string) => string {
  return (s) => (n <= 0 ? s : s.slice(n));
}

export function dropRight(n: number): (s: string) => string {
  return (s) => (n <= 0 ? s : s.slice(0, Math.max(s.length - n, 0)));
}

export function slice(from: number): (to: number) => (s: string) => string {
  return (to) => (s) => {
    const n = s.length;
    const a = from < 0 ? Math.max(n + from, 0) : Math.min(from, n);
    const b = to < 0 ? Math.max(n + to, 0) : Math.min(to, n);
    return b > a ? s.slice(a, b) : "";
  };
}

export function contains(needle: string): (s: string) => boolean {
  return (s) => s.includes(needle);
}

export function startsWith(prefix: string): (s: string) => boolean {
  return (s) => s.startsWith(prefix);
}

export function endsWith(suffix: string): (s: string) => boolean {
  return (s) => s.endsWith(suffix);
}

export function indexes(needle: string): (s: string) => List<number> {
  return (s) => {
    const out: number[] = [];
    if (needle.length === 0) {
      return list(out);
    }
    let i = s.indexOf(needle);
    while (i >= 0) {
      out.push(i);
      i = s.indexOf(needle, i + 1);
    }
    return list(out);
  };
}

export const indices = indexes;

export function replace(from: string): (to: string) => (s: string) => string {
  return (to) => (s) => s.split(from).join(to);
}

export function repeat(n: number): (s: string) => string {
  return (s) => (n <= 0 ? "" : s.repeat(n));
}

export function padLeft(n: number): (c: Char) => (s: string) => string {
  return (c) => (s) => {
    const need = n - s.length;
    return need <= 0 ? s : String.fromCodePoint(c.c).repeat(need) + s;
  };
}

export function padRight(n: number): (c: Char) => (s: string) => string {
  return (c) => (s) => {
    const need = n - s.length;
    return need <= 0 ? s : s + String.fromCodePoint(c.c).repeat(need);
  };
}

/** Elm's `pad` centres, putting the extra character on the right when the padding is odd. */
export function pad(n: number): (c: Char) => (s: string) => string {
  return (c) => (s) => {
    const fill = String.fromCodePoint(c.c);
    const total = n - s.length;
    if (total <= 0) {
      return s;
    }
    const half = total / 2;
    return fill.repeat(Math.ceil(half)) + s + fill.repeat(Math.floor(half));
  };
}

export function toInt(s: string): Maybe<number> {
  return /^[+-]?\d+$/.test(s.trim()) ? c1("Just", parseInt(s, 10)) : c0("Nothing");
}

export function toFloat(s: string): Maybe<number> {
  const t = s.trim();
  if (t.length === 0 || Number.isNaN(Number(t))) {
    return c0("Nothing");
  }
  return c1("Just", Number(t));
}

export function toList(s: string): List<Char> {
  const out: Char[] = [];
  for (const ch of s) {
    out.push(chr(ch.codePointAt(0)!));
  }
  return list(out);
}

export function fromList(cs: List<Char>): string {
  let out = "";
  for (let cur = cs; cur.$ === "::"; cur = cur.b) {
    out += String.fromCodePoint(cur.a.c);
  }
  return out;
}

export function map(f: (c: Char) => Char): (s: string) => string {
  return (s) => {
    let out = "";
    for (const ch of s) {
      out += String.fromCodePoint(f(chr(ch.codePointAt(0)!)).c);
    }
    return out;
  };
}

export function filter(f: (c: Char) => boolean): (s: string) => string {
  return (s) => {
    let out = "";
    for (const ch of s) {
      if (f(chr(ch.codePointAt(0)!))) {
        out += ch;
      }
    }
    return out;
  };
}

export function all(f: (c: Char) => boolean): (s: string) => boolean {
  return (s) => {
    for (const ch of s) {
      if (!f(chr(ch.codePointAt(0)!))) {
        return false;
      }
    }
    return true;
  };
}

export function any(f: (c: Char) => boolean): (s: string) => boolean {
  return (s) => {
    for (const ch of s) {
      if (f(chr(ch.codePointAt(0)!))) {
        return true;
      }
    }
    return false;
  };
}

export function foldl<b>(f: (c: Char) => (acc: b) => b): (init: b) => (s: string) => b {
  return (init) => (s) => {
    let acc = init;
    for (const ch of s) {
      acc = f(chr(ch.codePointAt(0)!))(acc);
    }
    return acc;
  };
}

export function foldr<b>(f: (c: Char) => (acc: b) => b): (init: b) => (s: string) => b {
  return (init) => (s) => {
    const cs = Array.from(s);
    let acc = init;
    for (let i = cs.length - 1; i >= 0; i--) {
      acc = f(chr(cs[i].codePointAt(0)!))(acc);
    }
    return acc;
  };
}
