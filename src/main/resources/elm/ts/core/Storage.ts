// `Storage` — an elm-lang extension over `localStorage`, matching the JavaScript backend's runtime.

import { c0, c1, Cmd, cmd, Maybe } from "./Kernel";

export function save<msg>(key: string): (value: string) => Cmd<msg> {
  return (value) =>
    cmd<msg>(() => {
      try {
        window.localStorage.setItem(key, value);
      } catch {
        // A full or disabled store is not an error Elm can see; saving is best-effort.
      }
    });
}

export function load(key: string): <msg>(toMsg: (value: Maybe<string>) => msg) => Cmd<msg> {
  return <msg>(toMsg: (value: Maybe<string>) => msg) =>
    cmd<msg>((dispatch) => {
      let stored: string | null = null;
      try {
        stored = window.localStorage.getItem(key);
      } catch {
        stored = null;
      }
      dispatch(toMsg(stored === null ? c0("Nothing") : c1("Just", stored)));
    });
}
