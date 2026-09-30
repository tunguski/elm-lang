// Elm's `Platform.Sub`.

import { List, Sub, subBatch, subMap, subNone } from "../Kernel";

export type { Sub };

export const none: Sub<never> = subNone;

/** Open in its element type for the same reason `Platform.Cmd.batch` is. */
export function batch<msg>(subs: List<Sub<any>>): Sub<msg> {
  return subBatch(subs as List<Sub<msg>>);
}

export function map<a, b>(f: (a: a) => b): (s: Sub<a>) => Sub<b> {
  return (s) => subMap(f, s);
}
