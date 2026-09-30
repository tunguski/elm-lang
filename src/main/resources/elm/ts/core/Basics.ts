// Elm's `Basics`. Every function is curried, because that is Elm's calling convention and the
// compiler emits `f(a)(b)` for a two-argument application.

import { cmp, ord, Order } from "./Kernel";

export type { Order };

export const pi = Math.PI;
export const e = Math.E;

export function identity<a>(x: a): a {
  return x;
}

export function always<a>(a: a): (b: unknown) => a {
  return () => a;
}

export function never(n: never): never {
  throw new Error("Basics.never: a Never value was somehow created");
}

export function not(b: boolean): boolean {
  return !b;
}

export function xor(a: boolean): (b: boolean) => boolean {
  return (b) => a !== b;
}

export function negate(n: number): number {
  return -n;
}

export function abs(n: number): number {
  return Math.abs(n);
}

export function sqrt(n: number): number {
  return Math.sqrt(n);
}

export function round(n: number): number {
  // Elm rounds half away from zero; JS `Math.round` rounds half toward +Infinity.
  return n < 0 ? -Math.round(-n) : Math.round(n);
}

export function floor(n: number): number {
  return Math.floor(n);
}

export function ceiling(n: number): number {
  return Math.ceil(n);
}

export function truncate(n: number): number {
  return Math.trunc(n);
}

export function toFloat(n: number): number {
  return n;
}

/** `modBy n x` — the result takes the divisor's sign, unlike JavaScript's `%`. */
export function modBy(n: number): (x: number) => number {
  return (x) => {
    const r = x % n;
    return r !== 0 && r < 0 !== n < 0 ? r + n : r;
  };
}

export function remainderBy(n: number): (x: number) => number {
  return (x) => x % n;
}

export function max<a>(a: a): (b: a) => a {
  return (b) => (cmp(a, b) >= 0 ? a : b);
}

export function min<a>(a: a): (b: a) => a {
  return (b) => (cmp(a, b) <= 0 ? a : b);
}

export function clamp<a>(lo: a): (hi: a) => (x: a) => a {
  return (hi) => (x) => (cmp(x, lo) < 0 ? lo : cmp(x, hi) > 0 ? hi : x);
}

export function compare<a>(a: a): (b: a) => Order {
  return (b) => ord(cmp(a, b));
}

export function isNaN_(n: number): boolean {
  return Number.isNaN(n);
}

export { isNaN_ as isNaN };

export function isInfinite(n: number): boolean {
  return n === Infinity || n === -Infinity;
}

export function degrees(d: number): number {
  return (d * Math.PI) / 180;
}

export function radians(r: number): number {
  return r;
}

export function turns(t: number): number {
  return 2 * Math.PI * t;
}

export const sin = Math.sin;
export const cos = Math.cos;
export const tan = Math.tan;
export const asin = Math.asin;
export const acos = Math.acos;
export const atan = Math.atan;

export function atan2(y: number): (x: number) => number {
  return (x) => Math.atan2(y, x);
}

export function logBase(b: number): (x: number) => number {
  return (x) => Math.log(x) / Math.log(b);
}

export function toPolar(p: { $: "#"; vs: [number, number] }): { $: "#"; vs: [number, number] } {
  const [x, y] = p.vs;
  return { $: "#", vs: [Math.sqrt(x * x + y * y), Math.atan2(y, x)] };
}

export function fromPolar(p: { $: "#"; vs: [number, number] }): { $: "#"; vs: [number, number] } {
  const [r, theta] = p.vs;
  return { $: "#", vs: [r * Math.cos(theta), r * Math.sin(theta)] };
}
