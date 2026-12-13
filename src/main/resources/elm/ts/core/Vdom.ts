// A virtual DOM and a patcher, for targets that do not bring their own.
//
// React and Mithril each have a vnode representation and a reconciler, so their targets build
// framework nodes directly. Angular has neither — it renders from templates compiled ahead of time,
// which an arbitrary Elm `view` function cannot be turned into — so its target builds this tree and
// patches the DOM from it. The algorithm is the JavaScript backend's, ported: compare by position,
// reuse a node when the tag matches, replace it when it does not.

import { Attribute, Handler } from "./Html/Internal";

/** The message mapping applied to everything leaving one element; `Html.map` composes into it. */
export type Mapper = { fn: (msg: any) => any };

export type VNode<msg> =
  | { $: "text"; text: string }
  | {
      $: "elem";
      tag: string;
      ns: string | null;
      attrs: ReadonlyArray<Attribute<msg>>;
      kids: ReadonlyArray<VNode<msg>>;
      mapper: Mapper;
    };

const SVG_NS = "http://www.w3.org/2000/svg";

export function textNode(text: string): VNode<never> {
  return { $: "text", text };
}

export function elem<msg>(
  tag: string,
  attrs: ReadonlyArray<Attribute<msg>>,
  kids: ReadonlyArray<VNode<msg>>,
): VNode<msg> {
  return { $: "elem", tag, ns: null, attrs, kids, mapper: { fn: (x) => x } };
}

/** Composes `f` into every mapper in the subtree — the inner mapping first, then `f`. */
export function mapSubtree<a, b>(node: VNode<a>, f: (msg: a) => b): VNode<b> {
  if (node.$ === "elem") {
    const inner = node.mapper.fn;
    node.mapper.fn = (msg) => f(inner(msg));
    for (const kid of node.kids) {
      mapSubtree(kid, f);
    }
  }
  return node as unknown as VNode<b>;
}

type ListenerSlot = {
  fn: EventListener;
  handler: Handler<any> | null;
  mapper: Mapper;
  dispatch: (msg: any) => void;
};

/** What a rendered element remembers, so the next patch can tell what actually changed. */
type Rendered = {
  vnode: VNode<any>;
  listeners: Map<string, ListenerSlot>;
  style: string;
};

const rendered = new WeakMap<Node, Rendered>();

/** Renders `next` into `container`, reusing whatever is already there. */
export function patchInto<msg>(
  container: Element,
  next: ReadonlyArray<VNode<msg>>,
  dispatch: (msg: msg) => void,
): void {
  const ns = elementNs(container);
  for (let i = 0; i < next.length; i++) {
    const before = container.childNodes[i] ?? null;
    const node = patch(before, next[i], dispatch, ns);
    if (before === null) {
      container.appendChild(node);
    } else if (before !== node) {
      container.replaceChild(node, before);
    }
  }
  while (container.childNodes.length > next.length) {
    container.removeChild(container.lastChild!);
  }
}

function elementNs(el: Element): string | null {
  return el.namespaceURI === SVG_NS ? SVG_NS : null;
}

/** Patches one node, returning the node that should sit in this position. */
function patch<msg>(
  current: Node | null,
  next: VNode<msg>,
  dispatch: (msg: msg) => void,
  ns: string | null,
): Node {
  if (next.$ === "text") {
    if (current !== null && current.nodeType === Node.TEXT_NODE) {
      if (current.nodeValue !== next.text) {
        current.nodeValue = next.text;
      }
      return current;
    }
    return window.document.createTextNode(next.text);
  }

  const childNs = next.tag === "svg" ? SVG_NS : next.tag === "foreignObject" ? null : ns;
  const reusable =
    current !== null &&
    current.nodeType === Node.ELEMENT_NODE &&
    (current as Element).tagName.toLowerCase() === next.tag.toLowerCase();

  const el = reusable
    ? (current as Element)
    : childNs === SVG_NS
      ? window.document.createElementNS(SVG_NS, next.tag)
      : window.document.createElement(next.tag);

  applyAttributes(el, next, dispatch, reusable ? rendered.get(el) : undefined);

  for (let i = 0; i < next.kids.length; i++) {
    const before = el.childNodes[i] ?? null;
    const child = patch(before, next.kids[i], dispatch, childNs);
    if (before === null) {
      el.appendChild(child);
    } else if (before !== child) {
      el.replaceChild(child, before);
    }
  }
  while (el.childNodes.length > next.kids.length) {
    el.removeChild(el.lastChild!);
  }
  return el;
}

function applyAttributes<msg>(
  el: Element,
  next: Extract<VNode<msg>, { $: "elem" }>,
  dispatch: (msg: msg) => void,
  previous: Rendered | undefined,
): void {
  const listeners = previous?.listeners ?? new Map<string, ListenerSlot>();
  for (const slot of listeners.values()) {
    slot.handler = null;
  }
  const wanted = new Set<string>();
  let style = "";

  for (const a of next.attrs) {
    switch (a.$) {
      case "attr":
        wanted.add(a.name);
        if (el.getAttribute(a.name) !== a.value) {
          el.setAttribute(a.name, a.value);
        }
        break;
      case "prop":
        wanted.add(a.name);
        if ((el as any)[a.name] !== a.value) {
          (el as any)[a.name] = a.value;
        }
        break;
      case "style":
        style += a.name + ":" + a.value + ";";
        break;
      case "event": {
        // Stable per-event dispatcher: refresh handler/mapper in place without DOM churn.
        const domEvent = a.name === "check" ? "change" : a.name;
        const slot = listeners.get(domEvent);
        if (slot !== undefined) {
          slot.handler = a.handler;
          slot.mapper = next.mapper;
          slot.dispatch = dispatch;
        } else {
          const fresh: ListenerSlot = {
            fn: (e: Event) => {
              const h = fresh.handler;
              if (h === null) return;
              if (h.stopPropagation) e.stopPropagation();
              if (h.preventDefault) e.preventDefault();
              const msg = h.run(e);
              if (msg !== null) fresh.dispatch(fresh.mapper.fn(msg));
            },
            handler: a.handler,
            mapper: next.mapper,
            dispatch,
          };
          el.addEventListener(domEvent, fresh.fn);
          listeners.set(domEvent, fresh);
        }
        break;
      }
    }
  }
  if (style !== (previous?.style ?? "")) {
    if (style !== "") {
      el.setAttribute("style", style);
    } else if (el.hasAttribute("style")) {
      el.removeAttribute("style");
    }
  }

  // Drop attributes the previous render set that this one does not.
  if (previous !== undefined && previous.vnode.$ === "elem") {
    for (const a of previous.vnode.attrs) {
      if ((a.$ === "attr" || a.$ === "prop") && !wanted.has(a.name)) {
        el.removeAttribute(a.name);
      }
    }
  }
  rendered.set(el, { vnode: next, listeners, style });
}
