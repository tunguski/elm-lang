// Elm's `Json.Decode`.
//
// A decoder is a function from a JSON value to a `Result`, and its failures carry the path they
// happened at — so `errorToString` can say "problem at json.users[2].name" the way Elm does, rather
// than just naming the field that went wrong.

import {
  Arr,
  c0,
  c1,
  Dict,
  dictFromArray,
  list,
  List,
  Maybe,
  Result,
  show,
  toArray,
  Tuple2,
  tuple2,
} from "../Kernel";
import { Value } from "./Encode";

export type { Value };

/** Where and why a decode failed. Mirrors Elm's `Json.Decode.Error`. */
export type Error =
  | { $: "Field"; _: [string, Error] }
  | { $: "Index"; _: [number, Error] }
  | { $: "OneOf"; _: [List<Error>] }
  | { $: "Failure"; _: [string, Value] };

export type Decoder<a> = { $: "Decoder"; run: (value: Value) => Result<Error, a> };

function decoder<a>(run: (value: Value) => Result<Error, a>): Decoder<a> {
  return { $: "Decoder", run };
}

function fail<a>(message: string, value: Value): Result<Error, a> {
  return c1("Err", c2Failure(message, value));
}

function c2Failure(message: string, value: Value): Error {
  return { $: "Failure", _: [message, value] };
}

// ------------------------------------------------------------- primitives

export const string: Decoder<string> = decoder((v) =>
  typeof v === "string" ? c1("Ok", v) : fail("Expecting a STRING", v),
);

export const bool: Decoder<boolean> = decoder((v) =>
  typeof v === "boolean" ? c1("Ok", v) : fail("Expecting a BOOL", v),
);

export const int: Decoder<number> = decoder((v) =>
  typeof v === "number" && Number.isInteger(v) ? c1("Ok", v) : fail("Expecting an INT", v),
);

export const float: Decoder<number> = decoder((v) =>
  typeof v === "number" ? c1("Ok", v) : fail("Expecting a FLOAT", v),
);

export const value: Decoder<Value> = decoder((v) => c1("Ok", v));

export function succeed<a>(x: a): Decoder<a> {
  return decoder(() => c1("Ok", x));
}

/** `fail` is a reserved-ish name here only because the local helper above took it. */
export function fail_<a>(message: string): Decoder<a> {
  return decoder((v) => fail(message, v));
}

export { fail_ as fail };

export function null_<a>(x: a): Decoder<a> {
  return decoder((v) => (v === null ? c1("Ok", x) : fail("Expecting null", v)));
}

export { null_ as null };

// ------------------------------------------------------------- structure

export function field(name: string): <a>(d: Decoder<a>) => Decoder<a> {
  return <a>(d: Decoder<a>) =>
    decoder<a>((v) => {
      if (v === null || typeof v !== "object" || Array.isArray(v) || !(name in v)) {
        return fail("Expecting an OBJECT with a field named `" + name + "`", v);
      }
      const inner = d.run((v as Record<string, Value>)[name]);
      return inner.$ === "Ok" ? inner : c1("Err", { $: "Field", _: [name, inner._[0]] } as Error);
    });
}

export function at(path: List<string>): <a>(d: Decoder<a>) => Decoder<a> {
  return <a>(d: Decoder<a>) => {
    let out = d;
    const names = toArray(path);
    for (let i = names.length - 1; i >= 0; i--) {
      out = field(names[i])<a>(out);
    }
    return out;
  };
}

export function index(i: number): <a>(d: Decoder<a>) => Decoder<a> {
  return <a>(d: Decoder<a>) =>
    decoder<a>((v) => {
      if (!Array.isArray(v)) {
        return fail("Expecting an ARRAY", v);
      }
      if (i < 0 || i >= v.length) {
        return fail("Expecting a LONGER array. Need index " + i, v);
      }
      const inner = d.run(v[i]);
      return inner.$ === "Ok" ? inner : c1("Err", { $: "Index", _: [i, inner._[0]] } as Error);
    });
}

export function list_<a>(d: Decoder<a>): Decoder<List<a>> {
  return decoder((v) => {
    if (!Array.isArray(v)) {
      return fail("Expecting a LIST", v);
    }
    const out: a[] = [];
    for (let i = 0; i < v.length; i++) {
      const inner = d.run(v[i]);
      if (inner.$ !== "Ok") {
        return c1("Err", { $: "Index", _: [i, inner._[0]] } as Error);
      }
      out.push(inner._[0]);
    }
    return c1("Ok", list(out));
  });
}

export { list_ as list };

export function array<a>(d: Decoder<a>): Decoder<Arr<a>> {
  return map<List<a>, Arr<a>>((xs) => ({ $: "Array", a: toArray(xs) }))(list_(d));
}

export function keyValuePairs<a>(d: Decoder<a>): Decoder<List<Tuple2<string, a>>> {
  return decoder((v) => {
    if (v === null || typeof v !== "object" || Array.isArray(v)) {
      return fail("Expecting an OBJECT", v);
    }
    const out: Array<Tuple2<string, a>> = [];
    for (const [k, raw] of Object.entries(v as Record<string, Value>)) {
      const inner = d.run(raw);
      if (inner.$ !== "Ok") {
        return c1("Err", { $: "Field", _: [k, inner._[0]] } as Error);
      }
      out.push(tuple2(k, inner._[0]));
    }
    return c1("Ok", list(out));
  });
}

export function dict<a>(d: Decoder<a>): Decoder<Dict<string, a>> {
  return map<List<Tuple2<string, a>>, Dict<string, a>>((pairs) =>
    dictFromArray(toArray(pairs).map((p) => [p.vs[0], p.vs[1]] as [string, a])),
  )(keyValuePairs(d));
}

export function maybe<a>(d: Decoder<a>): Decoder<Maybe<a>> {
  // Elm's `maybe` succeeds with Nothing whenever the inner decoder fails, for any reason.
  return decoder<Maybe<a>>((v) => {
    const inner = d.run(v);
    return c1("Ok", inner.$ === "Ok" ? c1("Just", inner._[0]) : c0("Nothing"));
  });
}

export function nullable<a>(d: Decoder<a>): Decoder<Maybe<a>> {
  // Unlike `maybe`, this only tolerates an explicit null — anything else still fails.
  return decoder<Maybe<a>>((v) => {
    if (v === null) {
      return c1("Ok", c0("Nothing"));
    }
    const inner = d.run(v);
    return inner.$ === "Ok" ? c1("Ok", c1("Just", inner._[0])) : inner;
  });
}

export function oneOf<a>(decoders: List<Decoder<a>>): Decoder<a> {
  return decoder((v) => {
    const errors: Error[] = [];
    for (const d of toArray(decoders)) {
      const inner = d.run(v);
      if (inner.$ === "Ok") {
        return inner;
      }
      errors.push(inner._[0]);
    }
    return c1("Err", { $: "OneOf", _: [list(errors)] } as Error);
  });
}

export function oneOrMore<a, v>(
  f: (first: a) => (rest: List<a>) => v,
): (d: Decoder<a>) => Decoder<v> {
  return (d) =>
    andThen<List<a>, v>((xs) => {
      const arr = toArray(xs);
      return arr.length === 0
        ? fail_<v>("Expecting a non-empty ARRAY")
        : succeed(f(arr[0])(list(arr.slice(1))));
    })(list_(d));
}

export function lazy<a>(thunk: (u: unknown) => Decoder<a>): Decoder<a> {
  // Elm's `lazy` takes a `() -> Decoder a`, which compiles to a one-argument function of unit.
  return decoder((v) => thunk(undefined).run(v));
}

// ------------------------------------------------------------- combining

export function map<a, b>(f: (x: a) => b): (d: Decoder<a>) => Decoder<b> {
  return (d) =>
    decoder<b>((v) => {
      const inner = d.run(v);
      return inner.$ === "Ok" ? c1("Ok", f(inner._[0])) : inner;
    });
}

export function andThen<a, b>(f: (x: a) => Decoder<b>): (d: Decoder<a>) => Decoder<b> {
  return (d) =>
    decoder<b>((v) => {
      const inner = d.run(v);
      return inner.$ === "Ok" ? f(inner._[0]).run(v) : inner;
    });
}

/** Runs several decoders over the same value and combines them, short-circuiting on the first error. */
function mapN(arity: number) {
  return (f: any) => {
    const collect = (decoders: Array<Decoder<any>>): Decoder<any> =>
      decoder((v) => {
        let out = f;
        for (const d of decoders) {
          const inner = d.run(v);
          if (inner.$ !== "Ok") {
            return inner;
          }
          out = out(inner._[0]);
        }
        return c1("Ok", out);
      });
    // Gather `arity` decoders one curried argument at a time.
    const gather = (got: Array<Decoder<any>>): any =>
      got.length === arity ? collect(got) : (d: Decoder<any>) => gather(got.concat([d]));
    return gather([]);
  };
}

export const map2: <a, b, v>(
  f: (a: a) => (b: b) => v,
) => (da: Decoder<a>) => (db: Decoder<b>) => Decoder<v> = mapN(2);

export const map3: <a, b, c, v>(
  f: (a: a) => (b: b) => (c: c) => v,
) => (da: Decoder<a>) => (db: Decoder<b>) => (dc: Decoder<c>) => Decoder<v> = mapN(3);

export const map4: <a, b, c, d, v>(
  f: (a: a) => (b: b) => (c: c) => (d: d) => v,
) => (da: Decoder<a>) => (db: Decoder<b>) => (dc: Decoder<c>) => (dd: Decoder<d>) => Decoder<v> =
  mapN(4);

export const map5: <a, b, c, d, e, v>(
  f: (a: a) => (b: b) => (c: c) => (d: d) => (e: e) => v,
) => (
  da: Decoder<a>,
) => (db: Decoder<b>) => (dc: Decoder<c>) => (dd: Decoder<d>) => (de: Decoder<e>) => Decoder<v> =
  mapN(5);

export const map6: (f: any) => any = mapN(6);
export const map7: (f: any) => any = mapN(7);
export const map8: (f: any) => any = mapN(8);

// ------------------------------------------------------------- running

export function decodeValue<a>(d: Decoder<a>): (v: Value) => Result<Error, a> {
  return (v) => d.run(v);
}

export function decodeString<a>(d: Decoder<a>): (s: string) => Result<Error, a> {
  return (s) => {
    let parsed: Value;
    try {
      parsed = JSON.parse(s);
    } catch (e) {
      return c1("Err", c2Failure("This is not valid JSON! " + String(e), s));
    }
    return d.run(parsed);
  };
}

export function errorToString(e: Error): string {
  return describe(e, "");
}

function describe(e: Error, path: string): string {
  switch (e.$) {
    case "Field":
      return describe(e._[1], path + "." + e._[0]);
    case "Index":
      return describe(e._[1], path + "[" + e._[0] + "]");
    case "OneOf": {
      const all = toArray(e._[0]);
      if (all.length === 0) {
        return "Ran into a Json.Decode.oneOf with no possibilities" + (path === "" ? "!" : " at json" + path);
      }
      return (
        "The Json.Decode.oneOf at json" +
        path +
        " failed in the following " +
        all.length +
        " ways:\n\n" +
        all.map((x, i) => "(" + (i + 1) + ") " + describe(x, "")).join("\n\n")
      );
    }
    case "Failure":
      return (
        "Problem with the value at json" +
        path +
        ":\n\n    " +
        JSON.stringify(e._[1], null, 4) +
        "\n\n" +
        e._[0]
      );
  }
}

/** Used by the runtime when it needs a value's Elm-side rendering in an error message. */
export function showValue(v: Value): string {
  return show(v);
}
