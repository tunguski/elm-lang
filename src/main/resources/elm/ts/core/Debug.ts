// Elm's `Debug`.

import { show } from "./Kernel";

export const toString = (v: unknown): string => show(v);

export function log<a>(label: string): (value: a) => a {
  return (value) => {
    console.log(label + ": " + show(value));
    return value;
  };
}

export function todo(message: string): never {
  throw new Error("TODO: " + message);
}
