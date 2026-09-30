// Elm's `Url`.
//
// The record shape is elm/url's, field for field, because the type checker's signature for
// `Url.fromString` is that record — a `Url` here is not an opaque type.

import { c0, c1, Maybe } from "./Kernel";

export type Protocol = { $: "Http"; _: [] } | { $: "Https"; _: [] };

export type Url = {
  protocol: Protocol;
  host: string;
  port_: Maybe<number>;
  path: string;
  query: Maybe<string>;
  fragment: Maybe<string>;
};

export function fromString(s: string): Maybe<Url> {
  const lower = s.toLowerCase();
  if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
    return c0("Nothing");
  }
  let parsed: URL;
  try {
    parsed = new URL(s);
  } catch {
    return c0("Nothing");
  }
  return c1("Just", {
    protocol: c0(parsed.protocol === "https:" ? "Https" : "Http") as Protocol,
    host: parsed.hostname,
    port_: parsed.port === "" ? c0("Nothing") : c1("Just", Number(parsed.port)),
    path: parsed.pathname,
    // elm/url stores these without their leading `?` and `#`, and absent rather than empty.
    query: parsed.search === "" ? c0("Nothing") : c1("Just", parsed.search.slice(1)),
    fragment: parsed.hash === "" ? c0("Nothing") : c1("Just", parsed.hash.slice(1)),
  });
}

export function toString(url: Url): string {
  const scheme = url.protocol.$ === "Https" ? "https://" : "http://";
  const port = url.port_.$ === "Just" ? ":" + url.port_._[0] : "";
  const query = url.query.$ === "Just" ? "?" + url.query._[0] : "";
  const fragment = url.fragment.$ === "Just" ? "#" + url.fragment._[0] : "";
  return scheme + url.host + port + url.path + query + fragment;
}

export function percentEncode(s: string): string {
  // encodeURIComponent leaves !'()* alone; elm/url percent-encodes them.
  return encodeURIComponent(s).replace(
    /[!'()*]/g,
    (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase(),
  );
}

export function percentDecode(s: string): Maybe<string> {
  try {
    return c1("Just", decodeURIComponent(s));
  } catch {
    return c0("Nothing");
  }
}
