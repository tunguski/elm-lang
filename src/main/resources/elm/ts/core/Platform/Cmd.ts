// Elm's `Platform.Cmd`.

import { Cmd, cmdBatch, cmdMap, cmdNone, List } from "../Kernel";

export type { Cmd };

export const none: Cmd<never> = cmdNone;

/**
 * Elm types this as `List (Cmd msg) -> Cmd msg`; here the element type is left open.
 *
 * A batch almost always holds commands carrying *different* constructors of the same `Msg`, and
 * TypeScript unions those into `Cmd<A> | Cmd<B>` rather than seeing one `Cmd<Msg>` — so demanding
 * a single element type would reject every realistic call. The result type is still exact, and
 * context supplies it.
 */
export function batch<msg>(cmds: List<Cmd<any>>): Cmd<msg> {
  return cmdBatch(cmds as List<Cmd<msg>>);
}

export function map<a, b>(f: (a: a) => b): (c: Cmd<a>) => Cmd<b> {
  return (c) => cmdMap(f, c);
}
