// Elm's `Random`.
//
// The same PCG generator elm/random uses, so `Random.step` with a given `initialSeed` produces the
// same sequence here as under the interpreter — a seeded generator stays reproducible across
// backends, which is the only reason to have a seed type at all.

import { c1, Cmd, cmd, list, List, toArray, Tuple2, tuple2 } from "./Kernel";

export type Seed = { $: "Seed"; _: [number, number] };

export type Generator<a> = { $: "Generator"; step: (seed: Seed) => Tuple2<a, Seed> };

function generator<a>(step: (seed: Seed) => Tuple2<a, Seed>): Generator<a> {
  return { $: "Generator", step };
}

// --- PCG-XSH-RR 32/64, as elm/random implements it (all arithmetic kept in uint32) ---

function toUint32(n: number): number {
  return n >>> 0;
}

function next(seed: Seed): Seed {
  const state = toUint32(Math.imul(seed._[0], 1664525) + seed._[1]);
  return { $: "Seed", _: [state, seed._[1]] };
}

function peel(seed: Seed): number {
  const state = seed._[0];
  const word = Math.imul(state ^ (state >>> ((state >>> 28) + 4)), 277803737);
  return toUint32((word >>> 22) ^ word);
}

export function initialSeed(x: number): Seed {
  const zero: Seed = { $: "Seed", _: [0, 1013904223] };
  const stepped = next(zero);
  const state = toUint32(stepped._[0] + toUint32(x));
  return next({ $: "Seed", _: [state, stepped._[1]] });
}

/** A seed derived from the clock, for the `Random.generate` command. */
function seedFromClock(): Seed {
  return initialSeed(toUint32(Date.now() ^ Math.floor(Math.random() * 0xffffffff)));
}

export function step<a>(g: Generator<a>): (seed: Seed) => Tuple2<a, Seed> {
  return (seed) => g.step(seed);
}

// ------------------------------------------------------------ generators

export function int(lo: number): (hi: number) => Generator<number> {
  return (hi) =>
    generator((seed) => {
      const low = Math.min(lo, hi);
      const high = Math.max(lo, hi);
      const range = high - low + 1;
      // A power-of-two range can be masked without bias; otherwise reject the biased tail.
      if ((range - 1 & range) === 0) {
        const value = toUint32((range - 1) & peel(seed)) + low;
        return tuple2(value, next(seed));
      }
      const threshold = toUint32(toUint32(-range >>> 0) % range);
      let current = seed;
      for (;;) {
        const x = peel(current);
        current = next(current);
        if (x >= threshold) {
          return tuple2((x % range) + low, current);
        }
      }
    });
}

export function float(lo: number): (hi: number) => Generator<number> {
  return (hi) =>
    generator((seed) => {
      const high = peel(seed);
      const afterHigh = next(seed);
      const low = peel(afterHigh);
      const afterLow = next(afterHigh);
      // 53 significant bits assembled from two 32-bit draws, as elm/random does.
      const value = ((high >>> 5) * 67108864 + (low >>> 6)) / 9007199254740992;
      const range = Math.abs(hi - lo);
      const scaled = value * range + lo;
      return tuple2(scaled, afterLow);
    });
}

export function constant<a>(x: a): Generator<a> {
  return generator((seed) => tuple2(x, seed));
}

export function map<a, b>(f: (x: a) => b): (g: Generator<a>) => Generator<b> {
  return (g) =>
    generator((seed) => {
      const r = g.step(seed);
      return tuple2(f(r.vs[0]), r.vs[1]);
    });
}

export function andThen<a, b>(f: (x: a) => Generator<b>): (g: Generator<a>) => Generator<b> {
  return (g) =>
    generator((seed) => {
      const r = g.step(seed);
      return f(r.vs[0]).step(r.vs[1]);
    });
}

function mapN(arity: number) {
  return (f: any) => {
    const collect = (gens: Array<Generator<any>>): Generator<any> =>
      generator((seed) => {
        let out = f;
        let current = seed;
        for (const g of gens) {
          const r = g.step(current);
          out = out(r.vs[0]);
          current = r.vs[1];
        }
        return tuple2(out, current);
      });
    const gather = (got: Array<Generator<any>>): any =>
      got.length === arity ? collect(got) : (g: Generator<any>) => gather(got.concat([g]));
    return gather([]);
  };
}

export const map2: <a, b, c>(
  f: (a: a) => (b: b) => c,
) => (ga: Generator<a>) => (gb: Generator<b>) => Generator<c> = mapN(2);

export const map3: <a, b, c, d>(
  f: (a: a) => (b: b) => (c: c) => d,
) => (ga: Generator<a>) => (gb: Generator<b>) => (gc: Generator<c>) => Generator<d> = mapN(3);

export const map4: (f: any) => any = mapN(4);
export const map5: (f: any) => any = mapN(5);

export function pair<a, b>(ga: Generator<a>): (gb: Generator<b>) => Generator<Tuple2<a, b>> {
  return (gb) =>
    generator((seed) => {
      const ra = ga.step(seed);
      const rb = gb.step(ra.vs[1]);
      return tuple2(tuple2(ra.vs[0], rb.vs[0]), rb.vs[1]);
    });
}

export function list_(n: number): <a>(g: Generator<a>) => Generator<List<a>> {
  return <a>(g: Generator<a>) =>
    generator((seed) => {
      const out: a[] = [];
      let current = seed;
      for (let i = 0; i < n; i++) {
        const r = g.step(current);
        out.push(r.vs[0]);
        current = r.vs[1];
      }
      return tuple2(list(out), current);
    });
}

export { list_ as list };

export function uniform<a>(first: a): (rest: List<a>) => Generator<a> {
  return (rest) => {
    const all = [first, ...toArray(rest)];
    return map<number, a>((i) => all[i])(int(0)(all.length - 1));
  };
}

export function weighted<a>(
  first: Tuple2<number, a>,
): (rest: List<Tuple2<number, a>>) => Generator<a> {
  return (rest) => {
    const all = [first, ...toArray(rest)];
    const total = all.reduce((sum, p) => sum + Math.abs(p.vs[0]), 0);
    return map<number, a>((x) => {
      let remaining = x;
      for (const p of all) {
        remaining -= Math.abs(p.vs[0]);
        if (remaining <= 0) {
          return p.vs[1];
        }
      }
      return all[all.length - 1].vs[1];
    })(float(0)(total));
  };
}

export const independentSeed: Generator<Seed> = generator((seed) => {
  const a = peel(seed);
  const afterA = next(seed);
  const b = peel(afterA);
  const afterB = next(afterA);
  return tuple2({ $: "Seed", _: [toUint32(a), toUint32(b | 1)] } as Seed, afterB);
});

export function generate<a, msg>(toMsg: (x: a) => msg): (g: Generator<a>) => Cmd<msg> {
  return (g) =>
    cmd<msg>((dispatch) => {
      const r = g.step(seedFromClock());
      dispatch(toMsg(r.vs[0]));
    });
}
