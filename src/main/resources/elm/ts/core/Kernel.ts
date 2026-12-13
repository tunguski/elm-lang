// The Elm value model, in TypeScript.
//
// Identical at runtime to the JavaScript backend's kernel (src/main/resources/elm/js/kernel.js), so
// the two backends and the interpreter can be differential-tested against each other. The addition
// here is types: because a custom type's tag lives in `$` and its payload in a *tuple*-typed `_`,
// the shapes below are ordinary TypeScript discriminated unions — `switch (v.$)` narrows, and
// `v._[0]` is checked against the constructor's declared argument type rather than cast.

export type Unit = { $: "()" };
export type Char = { $: "Char"; c: number };
export type List<A> = { $: "[]" } | { $: "::"; a: A; b: List<A> };
export type Tuple2<A, B> = { $: "#"; vs: [A, B] };
export type Tuple3<A, B, C> = { $: "#"; vs: [A, B, C] };
// Elm itself stops at three, but this compiler's parser accepts wider tuples, so the runtime does.
export type Tuple4<A, B, C, D> = { $: "#"; vs: [A, B, C, D] };
export type Tuple5<A, B, C, D, E> = { $: "#"; vs: [A, B, C, D, E] };
export type Order = { $: "LT"; _: [] } | { $: "EQ"; _: [] } | { $: "GT"; _: [] };
export type Maybe<A> = { $: "Just"; _: [A] } | { $: "Nothing"; _: [] };
export type Result<E, A> = { $: "Ok"; _: [A] } | { $: "Err"; _: [E] };

/** A sorted association array — `toList`/`keys` come out key-ordered, as the interpreter's do. */
export type Dict<K, V> = { $: "Dict"; a: Array<[K, V]> };
export type Set_<A> = { $: "Set"; a: A[] };
export type Arr<A> = { $: "Array"; a: A[] };

/** A GLSL shader literal, kept opaque. */
export type Shader = { $: "Shader"; _: [string] };

// ---------------------------------------------------------------- builders

export const unit: Unit = { $: "()" };
export const nil: List<never> = { $: "[]" };

export function chr(c: number): Char {
  return { $: "Char", c };
}

export function shader(source: string): Shader {
  return { $: "Shader", _: [source] };
}

export function cons<A>(head: A, tail: List<A>): List<A> {
  return { $: "::", a: head, b: tail };
}

export function list<A>(items: readonly A[]): List<A> {
  let out: List<A> = nil;
  for (let i = items.length - 1; i >= 0; i--) {
    out = cons(items[i], out);
  }
  return out;
}

export function toArray<A>(xs: List<A>): A[] {
  const out: A[] = [];
  let cur = xs;
  while (cur.$ === "::") {
    out.push(cur.a);
    cur = cur.b;
  }
  return out;
}

export function tuple2<A, B>(a: A, b: B): Tuple2<A, B> {
  return { $: "#", vs: [a, b] };
}

export function tuple3<A, B, C>(a: A, b: B, c: C): Tuple3<A, B, C> {
  return { $: "#", vs: [a, b, c] };
}

export function tuple4<A, B, C, D>(a: A, b: B, c: C, d: D): Tuple4<A, B, C, D> {
  return { $: "#", vs: [a, b, c, d] };
}

export function tuple5<A, B, C, D, E>(a: A, b: B, c: C, d: D, e: E): Tuple5<A, B, C, D, E> {
  return { $: "#", vs: [a, b, c, d, e] };
}

// Custom-type constructors, one per arity. The compiler emits `$.c1("Just", x)` rather than an
// object literal because a literal's `_` would widen to `A[]`, which is not assignable to the
// declared `_: [A]`; going through a function pins the tuple type.

export function c0<T extends string>($: T): { $: T; _: [] } {
  return { $, _: [] };
}

export function c1<T extends string, A>($: T, a: A): { $: T; _: [A] } {
  return { $, _: [a] };
}

export function c2<T extends string, A, B>($: T, a: A, b: B): { $: T; _: [A, B] } {
  return { $, _: [a, b] };
}

export function c3<T extends string, A, B, C>($: T, a: A, b: B, c: C): { $: T; _: [A, B, C] } {
  return { $, _: [a, b, c] };
}

export function c4<T extends string, A, B, C, D>(
  $: T, a: A, b: B, c: C, d: D,
): { $: T; _: [A, B, C, D] } {
  return { $, _: [a, b, c, d] };
}

export function c5<T extends string, A, B, C, D, E>(
  $: T, a: A, b: B, c: C, d: D, e: E,
): { $: T; _: [A, B, C, D, E] } {
  return { $, _: [a, b, c, d, e] };
}

export function c6<T extends string, A, B, C, D, E, F>(
  $: T, a: A, b: B, c: C, d: D, e: E, f: F,
): { $: T; _: [A, B, C, D, E, F] } {
  return { $, _: [a, b, c, d, e, f] };
}

export function c7<T extends string, A, B, C, D, E, F, G>(
  $: T, a: A, b: B, c: C, d: D, e: E, f: F, g: G,
): { $: T; _: [A, B, C, D, E, F, G] } {
  return { $, _: [a, b, c, d, e, f, g] };
}

export function c8<T extends string, A, B, C, D, E, F, G, H>(
  $: T, a: A, b: B, c: C, d: D, e: E, f: F, g: G, h: H,
): { $: T; _: [A, B, C, D, E, F, G, H] } {
  return { $, _: [a, b, c, d, e, f, g, h] };
}

// -------------------------------------------------------- equality & order

/** Structural equality, matching the interpreter's `==` on every value the language can build. */
export function eq(x: any, y: any): boolean {
  if (x === y) {
    return true;
  }
  if (x === null || x === undefined || y === null || y === undefined || typeof x !== "object" || typeof y !== "object") {
    return false;
  }
  if (x.$ === "Char") {
    return y.$ === "Char" && x.c === y.c;
  }
  if (x.$ === "Dict" || x.$ === "Set" || x.$ === "Array") {
    if (x.$ !== y.$ || x.a.length !== y.a.length) {
      return false;
    }
    for (let i = 0; i < x.a.length; i++) {
      if (x.$ === "Dict") {
        if (!eq(x.a[i][0], y.a[i][0]) || !eq(x.a[i][1], y.a[i][1])) {
          return false;
        }
      } else if (!eq(x.a[i], y.a[i])) {
        return false;
      }
    }
    return true;
  }
  if (x.$ === "#") {
    for (let i = 0; i < x.vs.length; i++) {
      if (!eq(x.vs[i], y.vs[i])) {
        return false;
      }
    }
    return true;
  }
  if (x.$ === "::" || x.$ === "[]") {
    let a = x;
    let b = y;
    while (a.$ === "::" && b.$ === "::") {
      if (a === b) {
        return true;
      }
      if (!eq(a.a, b.a)) {
        return false;
      }
      a = a.b;
      b = b.b;
    }
    return a.$ === b.$;
  }
  if (x._ !== undefined) {
    if (x.$ !== y.$ || x._.length !== y._.length) {
      return false;
    }
    for (let i = 0; i < x._.length; i++) {
      if (!eq(x._[i], y._[i])) {
        return false;
      }
    }
    return true;
  }
  for (const k in x) {
    if (!eq(x[k], y[k])) {
      return false;
    }
  }
  return true;
}

/** Elm's `compare` over comparable values: numbers, strings, chars, lists and tuples of them. */
export function cmp(x: any, y: any): number {
  if (x === y) {
    return 0;
  }
  if (typeof x === "number" || typeof x === "string") {
    return x < y ? -1 : x > y ? 1 : 0;
  }
  if (x.$ === "Char") {
    return x.c < y.c ? -1 : x.c > y.c ? 1 : 0;
  }
  if (x.$ === "::" || x.$ === "[]") {
    let a = x;
    let b = y;
    while (a.$ === "::" && b.$ === "::") {
      if (a === b) {
        return 0;
      }
      const c = cmp(a.a, b.a);
      if (c !== 0) {
        return c;
      }
      a = a.b;
      b = b.b;
    }
    return (a.$ === "::" ? 1 : 0) - (b.$ === "::" ? 1 : 0);
  }
  if (x.$ === "#") {
    for (let i = 0; i < x.vs.length; i++) {
      const d = cmp(x.vs[i], y.vs[i]);
      if (d !== 0) {
        return d;
      }
    }
    return 0;
  }
  throw new Error("cannot compare");
}

const ORDER_LT: Order = c0("LT");
const ORDER_EQ: Order = c0("EQ");
const ORDER_GT: Order = c0("GT");

export function ord(c: number): Order {
  return c < 0 ? ORDER_LT : c === 0 ? ORDER_EQ : ORDER_GT;
}

export function ordToInt(o: Order): number {
  return o.$ === "LT" ? -1 : o.$ === "GT" ? 1 : 0;
}

// ---------------------------------------------------------------- operators

/** `++` over the two appendables Elm has: strings and lists (shares the right list's tail). */
export function append(x: any, y: any): any {
  if (typeof x === "string") {
    return x + y;
  }
  if (x.$ === "[]") {
    return y;
  }
  if (y.$ === "[]") {
    return x;
  }
  const arr = toArray(x);
  let out = y;
  for (let i = arr.length - 1; i >= 0; i--) {
    out = cons(arr[i], out);
  }
  return out;
}

/** `//` — integer division truncating toward zero, and `0` for a zero divisor as Elm has it. */
export function idiv(a: number, b: number): number {
  return b === 0 ? 0 : Math.trunc(a / b);
}

export function compose<A, B, C>(f: (b: B) => C, g: (a: A) => B): (a: A) => C {
  return (x) => f(g(x));
}

/**
 * `.field` used as a function.
 *
 * Deliberately not generic in the record. A generic accessor cannot be passed where a concrete
 * function type is expected — which is the only place Elm ever uses one, as in
 * `List.map .name people` — so the precision would cost more than it buys.
 */
export function access<K extends string>(k: K): (r: any) => any {
  return (r: any) => r[k];
}

const OPS: Record<string, (a: any) => (b: any) => any> = {
  "+": (a) => (b) => a + b,
  "-": (a) => (b) => a - b,
  "*": (a) => (b) => a * b,
  "/": (a) => (b) => a / b,
  "//": (a) => (b) => idiv(a, b),
  "^": (a) => (b) => Math.pow(a, b),
  "==": (a) => (b) => eq(a, b),
  "/=": (a) => (b) => !eq(a, b),
  "<": (a) => (b) => cmp(a, b) < 0,
  ">": (a) => (b) => cmp(a, b) > 0,
  "<=": (a) => (b) => cmp(a, b) <= 0,
  ">=": (a) => (b) => cmp(a, b) >= 0,
  "&&": (a) => (b) => a && b,
  "||": (a) => (b) => a || b,
  "++": (a) => (b) => append(a, b),
  "::": (a) => (b) => cons(a, b),
  "|>": (a) => (b) => b(a),
  "<|": (a) => (b) => a(b),
  "<<": (a) => (b) => compose(a, b),
  ">>": (a) => (b) => compose(b, a),
};

/** A built-in operator used as a value, e.g. `(+)` or `(++)`. */
export function op(name: string): (a: any) => (b: any) => any {
  const fn = OPS[name];
  if (fn === undefined) {
    throw new Error("unknown operator: " + name);
  }
  return fn;
}

// -------------------------------------------------------------------- show

/** `Debug.toString`, character for character what the interpreter's `Show.plain` produces. */
export function show(v: any, quoted = false): string {
  if (typeof v === "number") {
    return String(v);
  }
  if (typeof v === "boolean") {
    return v ? "True" : "False";
  }
  if (typeof v === "string") {
    return quoted ? '"' + v + '"' : v;
  }
  if (typeof v === "function") {
    return "<function>";
  }
  const t = v.$;
  if (t === "Char") {
    return quoted ? "'" + String.fromCodePoint(v.c) + "'" : String.fromCodePoint(v.c);
  }
  if (t === "()") {
    return "()";
  }
  if (t === "::" || t === "[]") {
    return "[" + toArray(v).map((x) => show(x, true)).join(",") + "]";
  }
  if (t === "#") {
    return "(" + v.vs.map((x: any) => show(x, true)).join(",") + ")";
  }
  if (t === "Dict") {
    return "Dict.fromList [" + v.a.map((e: any) => "(" + show(e[0], true) + "," + show(e[1], true) + ")").join(",") + "]";
  }
  if (t === "Set") {
    return "Set.fromList [" + v.a.map((e: any) => show(e, true)).join(",") + "]";
  }
  if (t === "Array") {
    return "Array.fromList [" + v.a.map((e: any) => show(e, true)).join(",") + "]";
  }
  if (t !== undefined) {
    return v._.length === 0 ? t : t + " " + v._.map(showArg).join(" ");
  }
  return "{ " + Object.keys(v).map((k) => k + " = " + show(v[k], true)).join(", ") + " }";
}

/** A constructor argument is parenthesised when it is itself applied, or a negative number. */
function showArg(x: any): string {
  const s = show(x, true);
  if (x && typeof x === "object" && x._ !== undefined && x._.length > 0) {
    return "(" + s + ")";
  }
  if (typeof x === "number" && x < 0) {
    return "(" + s + ")";
  }
  return s;
}

// ------------------------------------------------------------ sorted stores

/** Binary search; a negative result is `-(insertionPoint) - 1`, as `Arrays.binarySearch` has it. */
export function dictFind<K, V>(a: Array<[K, V]>, k: K): number {
  let lo = 0;
  let hi = a.length - 1;
  while (lo <= hi) {
    const m = (lo + hi) >> 1;
    const c = cmp(a[m][0], k);
    if (c < 0) {
      lo = m + 1;
    } else if (c > 0) {
      hi = m - 1;
    } else {
      return m;
    }
  }
  return -(lo + 1);
}

export function dictInsert<K, V>(d: Dict<K, V>, k: K, v: V): Dict<K, V> {
  const a = d.a.slice();
  const i = dictFind(a, k);
  if (i >= 0) {
    a[i] = [k, v];
  } else {
    a.splice(-i - 1, 0, [k, v]);
  }
  return { $: "Dict", a };
}

export function setFind<A>(a: A[], x: A): number {
  let lo = 0;
  let hi = a.length - 1;
  while (lo <= hi) {
    const m = (lo + hi) >> 1;
    const c = cmp(a[m], x);
    if (c < 0) {
      lo = m + 1;
    } else if (c > 0) {
      hi = m - 1;
    } else {
      return m;
    }
  }
  return -(lo + 1);
}

export function setInsert<A>(s: Set_<A>, x: A): Set_<A> {
  const a = s.a.slice();
  const i = setFind(a, x);
  if (i < 0) {
    a.splice(-i - 1, 0, x);
  }
  return { $: "Set", a };
}

/** Bulk build: sort once rather than insert n times, which would copy and splice n times. */
export function dictFromArray<K, V>(pairs: Array<[K, V]>): Dict<K, V> {
  pairs.sort((p, q) => cmp(p[0], q[0]));
  const a: Array<[K, V]> = [];
  for (let i = 0; i < pairs.length; i++) {
    // `fromList` is last-wins (a foldl of inserts), and Array.sort is stable, so among equal keys
    // the later entry is the one kept.
    if (i + 1 < pairs.length && cmp(pairs[i][0], pairs[i + 1][0]) === 0) {
      continue;
    }
    a.push(pairs[i]);
  }
  return { $: "Dict", a };
}

export function setFromArray<A>(items: A[]): Set_<A> {
  items.sort(cmp);
  const a: A[] = [];
  for (let i = 0; i < items.length; i++) {
    if (i > 0 && cmp(items[i - 1], items[i]) === 0) {
      continue;
    }
    a.push(items[i]);
  }
  return { $: "Set", a };
}

// ----------------------------------------------------------------- effects

/**
 * The effect model every framework target shares.
 *
 * A `Cmd` is a bag of one-shot effects, a `Sub` a bag of long-lived ones keyed so the runtime can
 * tell which to start and which to stop between two `subscriptions` calls. Nothing here knows how
 * the view is rendered, which is why React, Mithril and Angular can all drive the same update loop.
 */
export type Cmd<msg> = { $: "Cmd"; effects: Array<(dispatch: (m: msg) => void) => void> };

export type Subscription<msg> = {
  key: string;
  start: (dispatch: (m: msg) => void) => () => void;
};

export type Sub<msg> = { $: "Sub"; subs: Array<Subscription<msg>> };

export const cmdNone: Cmd<never> = { $: "Cmd", effects: [] };
export const subNone: Sub<never> = { $: "Sub", subs: [] };

export function cmd<msg>(effect: (dispatch: (m: msg) => void) => void): Cmd<msg> {
  return { $: "Cmd", effects: [effect] };
}

export function cmdBatch<msg>(cmds: List<Cmd<msg>>): Cmd<msg> {
  return { $: "Cmd", effects: toArray(cmds).flatMap((c) => c.effects) };
}

export function cmdMap<a, b>(f: (a: a) => b, c: Cmd<a>): Cmd<b> {
  return { $: "Cmd", effects: c.effects.map((e) => (dispatch: (m: b) => void) => e((m) => dispatch(f(m)))) };
}

export function subBatch<msg>(subs: List<Sub<msg>>): Sub<msg> {
  return { $: "Sub", subs: toArray(subs).flatMap((s) => s.subs) };
}

export function subMap<a, b>(f: (a: a) => b, s: Sub<a>): Sub<b> {
  return {
    $: "Sub",
    subs: s.subs.map((sub) => ({
      key: sub.key,
      start: (dispatch: (m: b) => void) => sub.start((m) => dispatch(f(m))),
    })),
  };
}

// ------------------------------------------------------------------- ports

/** A port channel, shared by the generated `port module` declarations and the app runtime. */
export type PortChannel = {
  name: string;
  subscribers: Array<(value: unknown) => void>;
  send(value: unknown): void;
};

const channels = new Map<string, PortChannel>();

export function channel(name: string): PortChannel {
  let c = channels.get(name);
  if (c === undefined) {
    c = {
      name,
      subscribers: [],
      send(value: unknown) {
        for (const f of this.subscribers.slice()) {
          f(value);
        }
      },
    };
    channels.set(name, c);
  }
  return c;
}

/** Every port the program declared, for the host page to wire `send`/`subscribe` onto. */
export function ports(): Record<string, PortChannel> {
  return Object.fromEntries(channels);
}

/** `port send : a -> Cmd msg` — hands the value to whatever the host subscribed with. */
export function outgoingPort<a, msg>(name: string): (value: a) => Cmd<msg> {
  const c = channel(name);
  return (value: a) => cmd<msg>(() => c.send(value));
}

/** `port receive : (a -> msg) -> Sub msg` — delivers what the host sends into the update loop. */
export function incomingPort<a, msg>(name: string): (toMsg: (value: a) => msg) => Sub<msg> {
  const c = channel(name);
  return (toMsg: (value: a) => msg) => ({
    $: "Sub",
    subs: [
      {
        key: "port:" + name,
        start: (dispatch: (m: msg) => void) => {
          const handler = (value: unknown) => dispatch(toMsg(value as a));
          c.subscribers.push(handler);
          return () => {
            const i = c.subscribers.indexOf(handler);
            if (i >= 0) {
              c.subscribers.splice(i, 1);
            }
          };
        },
      },
    ],
  });
}
