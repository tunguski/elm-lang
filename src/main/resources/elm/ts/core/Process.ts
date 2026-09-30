// Elm's `Process`.

import { c1, unit, Unit } from "./Kernel";
import { task, Task } from "./Task";

export type ProcessId = { $: "ProcessId"; _: [number] };

/**
 * The process a task is currently running inside, if any.
 *
 * `Process.kill` is almost always used to stop a sleeping loop, so a `sleep` started inside a
 * spawned process registers its timer here and `kill` clears it. A spawned task blocked on
 * something else — an in-flight HTTP request, say — still runs to completion; its result is
 * discarded either way, since `spawn` never delivers one.
 */
let current: number | null = null;

let nextId = 0;
const timers = new Map<number, Set<ReturnType<typeof setTimeout>>>();
const killed = new Set<number>();

export function sleep<x>(millis: number): Task<x, Unit> {
  const owner = current;
  return task<x, Unit>(
    () =>
      new Promise((resolve) => {
        if (owner !== null && killed.has(owner)) {
          return; // never settles, so the rest of a killed chain never runs
        }
        const timer = setTimeout(() => {
          if (owner !== null) {
            timers.get(owner)?.delete(timer);
          }
          resolve(c1("Ok", unit));
        }, millis);
        if (owner !== null) {
          let owned = timers.get(owner);
          if (owned === undefined) {
            owned = new Set();
            timers.set(owner, owned);
          }
          owned.add(timer);
        }
      }),
  );
}

export function spawn<x, y, a>(t: Task<x, a>): Task<y, ProcessId> {
  return task<y, ProcessId>(async () => {
    const id = nextId++;
    const outer = current;
    current = id;
    try {
      void t.run();
    } finally {
      current = outer;
    }
    return c1("Ok", { $: "ProcessId", _: [id] } as ProcessId);
  });
}

export function kill<x>(id: ProcessId): Task<x, Unit> {
  return task<x, Unit>(async () => {
    const pid = id._[0];
    killed.add(pid);
    for (const timer of timers.get(pid) ?? []) {
      clearTimeout(timer);
    }
    timers.delete(pid);
    return c1("Ok", unit);
  });
}
