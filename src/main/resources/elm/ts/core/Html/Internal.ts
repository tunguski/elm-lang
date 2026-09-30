// The attribute model, shared by every framework target.
//
// `Html.Attributes.class` and `Html.Events.onClick` build plain data — they do not touch the DOM or
// any framework API — so all three targets share one implementation of them, and only the step that
// turns this data into props differs. That is the seam that lets React, Mithril and Angular render
// the same compiled views.

/**
 * What a DOM event should do. `run` returns the message to dispatch, or null to ignore the event,
 * which is how a failing `Html.Events.on` decoder behaves in Elm.
 */
export type Handler<msg> = {
  run: (event: any) => msg | null;
  stopPropagation: boolean;
  preventDefault: boolean;
};

export type Attribute<msg> =
  | { $: "attr"; name: string; value: string }
  | { $: "prop"; name: string; value: unknown }
  | { $: "style"; name: string; value: string }
  | { $: "event"; name: string; handler: Handler<msg> };

export function attr<msg>(name: string, value: string): Attribute<msg> {
  return { $: "attr", name, value };
}

export function prop<msg>(name: string, value: unknown): Attribute<msg> {
  return { $: "prop", name, value };
}

export function styleAttr<msg>(name: string, value: string): Attribute<msg> {
  return { $: "style", name, value };
}

export function event<msg>(
  name: string,
  run: (e: any) => msg | null,
  options: { stopPropagation?: boolean; preventDefault?: boolean } = {},
): Attribute<msg> {
  return {
    $: "event",
    name,
    handler: {
      run,
      stopPropagation: options.stopPropagation ?? false,
      preventDefault: options.preventDefault ?? false,
    },
  };
}

/** Whether any of these attributes needs a dispatch function to be turned into props. */
export function hasEvents<msg>(attrs: ReadonlyArray<Attribute<msg>>): boolean {
  return attrs.some((a) => a.$ === "event");
}
