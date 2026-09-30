// Elm's `Task`.
//
// A task is a *lazy* promise of a `Result`: nothing runs until the runtime performs the command the
// task is wrapped in. Laziness is what makes a `Task` a value you can build, map and store without
// it having already happened — which is the whole difference between a task and a promise.

import { c1, Cmd, cmd, list, List, Result, toArray } from "./Kernel";

export type Task<x, a> = { $: "Task"; run: () => Promise<Result<x, a>> };

export function task<x, a>(run: () => Promise<Result<x, a>>): Task<x, a> {
  return { $: "Task", run };
}

export function succeed<x, a>(x: a): Task<x, a> {
  return task<x, a>(async () => c1("Ok", x));
}

export function fail<x, a>(error: x): Task<x, a> {
  return task<x, a>(async () => c1("Err", error));
}

export function map<x, a, b>(f: (x: a) => b): (t: Task<x, a>) => Task<x, b> {
  return (t) =>
    task(async () => {
      const r = await t.run();
      return r.$ === "Ok" ? c1("Ok", f(r._[0])) : r;
    });
}

export function mapError<x, y, a>(f: (x: x) => y): (t: Task<x, a>) => Task<y, a> {
  return (t) =>
    task(async () => {
      const r = await t.run();
      return r.$ === "Err" ? c1("Err", f(r._[0])) : r;
    });
}

export function andThen<x, a, b>(f: (x: a) => Task<x, b>): (t: Task<x, a>) => Task<x, b> {
  return (t) =>
    task(async () => {
      const r = await t.run();
      return r.$ === "Ok" ? await f(r._[0]).run() : r;
    });
}

export function onError<x, y, a>(f: (x: x) => Task<y, a>): (t: Task<x, a>) => Task<y, a> {
  return (t) =>
    task(async () => {
      const r = await t.run();
      return r.$ === "Err" ? await f(r._[0]).run() : r;
    });
}

/** Runs its tasks in sequence, stopping at the first failure — as Elm's do. */
export function sequence<x, a>(tasks: List<Task<x, a>>): Task<x, List<a>> {
  return task(async () => {
    const out: a[] = [];
    for (const t of toArray(tasks)) {
      const r = await t.run();
      if (r.$ !== "Ok") {
        return r;
      }
      out.push(r._[0]);
    }
    return c1("Ok", list(out));
  });
}

function mapN<x>(arity: number) {
  return (f: any) => {
    const collect = (tasks: Array<Task<x, any>>): Task<x, any> =>
      task(async () => {
        let out = f;
        for (const t of tasks) {
          const r = await t.run();
          if (r.$ !== "Ok") {
            return r;
          }
          out = out(r._[0]);
        }
        return c1("Ok", out);
      });
    const gather = (got: Array<Task<x, any>>): any =>
      got.length === arity ? collect(got) : (t: Task<x, any>) => gather(got.concat([t]));
    return gather([]);
  };
}

export const map2: <x, a, b, r>(
  f: (a: a) => (b: b) => r,
) => (ta: Task<x, a>) => (tb: Task<x, b>) => Task<x, r> = mapN(2);

export const map3: <x, a, b, c, r>(
  f: (a: a) => (b: b) => (c: c) => r,
) => (ta: Task<x, a>) => (tb: Task<x, b>) => (tc: Task<x, c>) => Task<x, r> = mapN(3);

export const map4: <x, a, b, c, d, r>(
  f: (a: a) => (b: b) => (c: c) => (d: d) => r,
) => (ta: Task<x, a>) => (tb: Task<x, b>) => (tc: Task<x, c>) => (td: Task<x, d>) => Task<x, r> =
  mapN(4);

// --------------------------------------------------------------- commands

/** `perform` is for tasks that cannot fail; a failure that happens anyway is dropped, as in Elm. */
export function perform<a, msg>(toMsg: (x: a) => msg): <x>(t: Task<x, a>) => Cmd<msg> {
  return <x>(t: Task<x, a>) =>
    cmd<msg>((dispatch) => {
      void t.run().then((r) => {
        if (r.$ === "Ok") {
          dispatch(toMsg(r._[0]));
        }
      });
    });
}

export function attempt<x, a, msg>(toMsg: (r: Result<x, a>) => msg): (t: Task<x, a>) => Cmd<msg> {
  return (t) =>
    cmd<msg>((dispatch) => {
      void t.run().then((r) => dispatch(toMsg(r)));
    });
}
