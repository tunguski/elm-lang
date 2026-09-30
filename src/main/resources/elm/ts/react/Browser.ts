// Elm's `Browser`, on React.
//
// The update loop itself is `Runtime.createStore`, which knows nothing about React; all that
// happens here is subscribing a component to that store and providing the dispatch the views read.

import { createElement, ReactNode, useEffect, useSyncExternalStore } from "react";
import { createRoot } from "react-dom/client";
import { Cmd, cmdNone, List, subNone, toArray, Tuple2, tuple2, Unit, unit } from "./Kernel";
import { createStore, Program as RuntimeProgram, Store } from "./Runtime";
import { applicationRuntime, ApplicationSpec, UrlRequest } from "./Application";
import { DispatchContext, Html } from "./Html";

/** What the view of a `Browser.document` or `Browser.application` produces. */
export type Document<msg> = { title: string; body: List<Html<msg>> };

export type { UrlRequest };

/**
 * A compiled Elm program: the behaviour the runtime drives, plus how to turn a model into a page.
 * `main` has this type, and `mount` is what the generated entry module calls.
 */
export type Program<flags, model, msg> = {
  runtime: RuntimeProgram<flags, model, msg>;
  render: (model: model) => { title: string | null; body: ReactNode };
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
    render: (model) => ({ title: null, body: spec.view(model) }),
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
    render: (model) => ({ title: null, body: spec.view(model) }),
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

/** The component that connects one store to React. */
function App<flags, model, msg>(props: {
  store: Store<model, msg>;
  render: Program<flags, model, msg>["render"];
}): ReactNode {
  const model = useSyncExternalStore(props.store.subscribe, props.store.getModel);
  const page = props.render(model);
  useEffect(() => {
    if (page.title !== null) {
      window.document.title = page.title;
    }
  }, [page.title]);
  return createElement(DispatchContext.Provider, { value: props.store.dispatch }, page.body);
}

/**
 * Mounts a program into a DOM node. Returns the store, so a host page (or a test) can dispatch into
 * the running program and read its model.
 */
export function mount<flags, model, msg>(
  program: Program<flags, model, msg>,
  container: Element,
  flags: flags,
): Store<model, msg> {
  const store = createStore(program.runtime, flags);
  createRoot(container).render(createElement(App<flags, model, msg>, { store, render: program.render }));
  return store;
}

export { unit };
