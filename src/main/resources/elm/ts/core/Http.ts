// Elm's `Http`, over `fetch`.
//
// An `Expect` is the part that turns a raw response into a message, which is why the decoding and
// the request are separate values in Elm: `Http.expectJson` knows how to read a body and nothing
// about how it was fetched.

import { c0, c1, Cmd, cmd, List, Maybe, Result, toArray, unit, Unit } from "./Kernel";
import { Decoder, errorToString } from "./Json/Decode";
import { Value } from "./Json/Encode";

export type Error =
  | { $: "BadUrl"; _: [string] }
  | { $: "Timeout"; _: [] }
  | { $: "NetworkError"; _: [] }
  | { $: "BadStatus"; _: [number] }
  | { $: "BadBody"; _: [string] };

export type Header = { $: "Header"; _: [string, string] };

export type Body = { $: "Body"; contentType: string | null; content: string | null };

/** What actually came back, before an `Expect` interprets it. */
export type RawResponse =
  | { kind: "good"; status: number; body: string }
  | { kind: "badurl"; url: string }
  | { kind: "timeout" }
  | { kind: "network" };

export type Expect<msg> = { $: "Expect"; onResponse: (r: RawResponse) => msg };

export function header(name: string): (value: string) => Header {
  return (value) => ({ $: "Header", _: [name, value] });
}

export const emptyBody: Body = { $: "Body", contentType: null, content: null };

export function stringBody(contentType: string): (content: string) => Body {
  return (content) => ({ $: "Body", contentType, content });
}

export function jsonBody(value: Value): Body {
  return { $: "Body", contentType: "application/json", content: JSON.stringify(value) };
}

// ---------------------------------------------------------------- expects

/** Shared by every `expect`: everything but a 2xx becomes the matching `Http.Error`. */
function onGoodStatus<a, msg>(
  toMsg: (r: Result<Error, a>) => msg,
  read: (body: string) => Result<Error, a>,
): (r: RawResponse) => msg {
  return (r) => {
    switch (r.kind) {
      case "badurl":
        return toMsg(c1("Err", { $: "BadUrl", _: [r.url] } as Error));
      case "timeout":
        return toMsg(c1("Err", { $: "Timeout", _: [] } as Error));
      case "network":
        return toMsg(c1("Err", { $: "NetworkError", _: [] } as Error));
      case "good":
        return r.status >= 200 && r.status < 300
          ? toMsg(read(r.body))
          : toMsg(c1("Err", { $: "BadStatus", _: [r.status] } as Error));
    }
  };
}

export function expectString<msg>(
  toMsg: (r: Result<Error, string>) => msg,
): Expect<msg> {
  return { $: "Expect", onResponse: onGoodStatus(toMsg, (body) => c1("Ok", body)) };
}

export function expectWhatever<msg>(toMsg: (r: Result<Error, Unit>) => msg): Expect<msg> {
  return { $: "Expect", onResponse: onGoodStatus(toMsg, () => c1("Ok", unit)) };
}

export function expectJson<a, msg>(
  toMsg: (r: Result<Error, a>) => msg,
): (decoder: Decoder<a>) => Expect<msg> {
  return (decoder) => ({
    $: "Expect",
    onResponse: onGoodStatus<a, msg>(toMsg, (body) => {
      let parsed: Value;
      try {
        parsed = JSON.parse(body);
      } catch (e) {
        return c1("Err", { $: "BadBody", _: [String(e)] } as Error);
      }
      const decoded = decoder.run(parsed);
      return decoded.$ === "Ok"
        ? decoded
        : c1("Err", { $: "BadBody", _: [errorToString(decoded._[0])] } as Error);
    }),
  });
}

// --------------------------------------------------------------- requests

type RequestSpec<msg> = {
  method: string;
  headers: List<Header>;
  url: string;
  body: Body;
  expect: Expect<msg>;
  timeout: Maybe<number>;
  tracker: Maybe<string>;
};

/** In-flight requests by tracker name, so `Http.cancel` could abort one. */
const tracked = new Map<string, AbortController>();

function send<msg>(spec: RequestSpec<msg>): Cmd<msg> {
  return cmd<msg>((dispatch) => {
    const controller = new AbortController();
    if (spec.tracker.$ === "Just") {
      tracked.get(spec.tracker._[0])?.abort();
      tracked.set(spec.tracker._[0], controller);
    }

    const headers: Record<string, string> = {};
    for (const h of toArray(spec.headers)) {
      headers[h._[0]] = h._[1];
    }
    if (spec.body.contentType !== null) {
      headers["Content-Type"] = spec.body.contentType;
    }

    let timedOut = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    if (spec.timeout.$ === "Just") {
      timer = setTimeout(() => {
        timedOut = true;
        controller.abort();
      }, spec.timeout._[0]);
    }

    const finish = (raw: RawResponse) => {
      if (timer !== null) {
        clearTimeout(timer);
      }
      if (spec.tracker.$ === "Just") {
        tracked.delete(spec.tracker._[0]);
      }
      dispatch(spec.expect.onResponse(raw));
    };

    void fetch(spec.url, {
      method: spec.method,
      headers,
      body: spec.body.content === null ? undefined : spec.body.content,
      signal: controller.signal,
      credentials: "same-origin",
    })
      .then(async (response) => {
        const body = await response.text();
        finish({ kind: "good", status: response.status, body });
      })
      .catch(() => {
        // fetch rejects for an aborted request and for a network failure alike, so the timeout flag
        // is what tells the two apart.
        finish(timedOut ? { kind: "timeout" } : { kind: "network" });
      });
  });
}

export function request<msg>(spec: RequestSpec<msg>): Cmd<msg> {
  return send(spec);
}

export function get<msg>(spec: { url: string; expect: Expect<msg> }): Cmd<msg> {
  return send({
    method: "GET",
    headers: { $: "[]" },
    url: spec.url,
    body: emptyBody,
    expect: spec.expect,
    timeout: c0("Nothing"),
    tracker: c0("Nothing"),
  });
}

export function post<msg>(spec: {
  url: string;
  body: Body;
  expect: Expect<msg>;
}): Cmd<msg> {
  return send({
    method: "POST",
    headers: { $: "[]" },
    url: spec.url,
    body: spec.body,
    expect: spec.expect,
    timeout: c0("Nothing"),
    tracker: c0("Nothing"),
  });
}

/** Aborts the in-flight request registered under this tracker, if there is one. */
export function cancel<msg>(tracker: string): Cmd<msg> {
  return cmd<msg>(() => {
    tracked.get(tracker)?.abort();
    tracked.delete(tracker);
  });
}
