// Elm's `Bitwise`. Every operation is on 32-bit signed integers, as in Elm.

export function and(a: number): (b: number) => number {
  return (b) => a & b;
}

export function or(a: number): (b: number) => number {
  return (b) => a | b;
}

export function xor(a: number): (b: number) => number {
  return (b) => a ^ b;
}

export function complement(a: number): number {
  return ~a;
}

export function shiftLeftBy(n: number): (a: number) => number {
  return (a) => a << n;
}

export function shiftRightBy(n: number): (a: number) => number {
  return (a) => a >> n;
}

export function shiftRightZfBy(n: number): (a: number) => number {
  return (a) => a >>> n;
}
