// Elm's `Browser`, on Mithril.
//
// The same `Runtime.createStore` the React target uses drives the update loop; all that changes is
// that a store change asks Mithril to redraw instead of notifying a React hook.

import m from "mithril";
import { Cmd, cmdNone, List, subNone, toArray, Tuple2, tuple2, Unit, unit } from "./Kernel";
import { createStore, Program as RuntimeProgram, Store } from "./Runtime";
import { applicationRuntime, ApplicationSpec, UrlRequest } from "./Application";
import { Html, setDispatch } from "./Html";

export type Document<msg> = { title: string; body: List<Html<msg>> };

export type { UrlRequest };

export type Program<flags, model, msg> = {
  runtime: RuntimeProgram<flags, model, msg>;
  render: (model: model) => { title: string | null; body: Array<Html<msg>> };
};

export function sandbox<model, msg>(spec: {
  init: model;
  update: (msg: msg) => (model: model) => model;
  view: (model: model) => Html<msg>;
}): Program<Unit, model, msg> {
  return {
    runtime: {
      init: () => tuple2(spec.init, cmdNone as Cmd<msg>),
      update: (msg) => (model) => tuple2(spec.update(msg)(model), cmdNone as Cmd<msg>),
      subscriptions: () => subNone,
    },
    render: (model) => ({ title: null, body: [spec.view(model)] }),
  };
}

export function element<flags, model, msg>(spec: {
  init: (flags: flags) => Tuple2<model, Cmd<msg>>;
  update: (msg: msg) => (model: model) => Tuple2<model, Cmd<msg>>;
  subscriptions: (model: model) => ReturnType<RuntimeProgram<flags, model, msg>["subscriptions"]>;
  view: (model: model) => Html<msg>;
}): Program<flags, model, msg> {
  return {
    runtime: { init: spec.init, update: spec.update, subscriptions: spec.subscriptions },
    render: (model) => ({ title: null, body: [spec.view(model)] }),
  };
}

export function document<flags, model, msg>(spec: {
  init: (flags: flags) => Tuple2<model, Cmd<msg>>;
  update: (msg: msg) => (model: model) => Tuple2<model, Cmd<msg>>;
  subscriptions: (model: model) => ReturnType<RuntimeProgram<flags, model, msg>["subscriptions"]>;
  view: (model: model) => Document<msg>;
}): Program<flags, model, msg> {
  return {
    runtime: { init: spec.init, update: spec.update, subscriptions: spec.subscriptions },
    render: (model) => {
      const doc = spec.view(model);
      return { title: doc.title, body: toArray(doc.body) };
    },
  };
}


/**
 * A URL-driven program. The routing half lives in `Application.ts` and is shared by every target;
 * all that is added here is how a model becomes a page.
 */
export function application<flags, model, msg>(
  spec: ApplicationSpec<flags, model, msg> & { view: (model: model) => Document<msg> },
): Program<flags, model, msg> {
  return {
    runtime: applicationRuntime(spec),
    render: (model) => {
      const doc = spec.view(model);
      return { title: doc.title, body: toArray(doc.body) };
    },
  };
}

export function mount<flags, model, msg>(
  program: Program<flags, model, msg>,
  container: Element,
  flags: flags,
): Store<model, msg> {
  const store = createStore(program.runtime, flags);
  setDispatch(store.dispatch);
  m.mount(container, {
    view: () => {
      const page = program.render(store.getModel());
      if (page.title !== null) {
        window.document.title = page.title;
      }
      return page.body;
    },
  });
  // Mithril redraws itself after a DOM event handler returns; a message from a command or a
  // subscription arrives outside that cycle, so ask for the redraw explicitly.
  store.subscribe(() => m.redraw());
  return store;
}

export { unit };
