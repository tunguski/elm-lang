// The Elm Architecture, with no framework in it.
//
// This is the piece worth keeping framework-neutral: the update loop, the command queue and the
// subscription bookkeeping are identical whether React, Mithril or Angular paints the result. Each
// target is then a few lines that subscribe to this store and re-render.

import { Cmd, Sub, Tuple2 } from "./Kernel";

/** The program's behaviour, as the generated `main` supplies it. */
export type Program<flags, model, msg> = {
  init: (flags: flags) => Tuple2<model, Cmd<msg>>;
  update: (msg: msg) => (model: model) => Tuple2<model, Cmd<msg>>;
  subscriptions: (model: model) => Sub<msg>;
};

export type Store<model, msg> = {
  getModel: () => model;
  dispatch: (msg: msg) => void;
  /** Registers a listener, returning the function that unregisters it. */
  subscribe: (listener: () => void) => () => void;
  /** Stops every running subscription — for teardown and for tests. */
  stop: () => void;
};

export function createStore<flags, model, msg>(
  program: Program<flags, model, msg>,
  flags: flags,
): Store<model, msg> {
  const started = program.init(flags);
  let model: model = started.vs[0];
  const listeners: Array<() => void> = [];
  const running = new Map<string, () => void>();

  // Commands dispatched while a message is being processed are queued rather than run inline, so a
  // command that dispatches synchronously cannot re-enter `update` half-way through the previous
  // one and observe a model that is neither the old nor the new one.
  let processing = false;
  const pending: Array<Cmd<msg>> = [];

  const store: Store<model, msg> = {
    getModel: () => model,
    dispatch,
    subscribe(listener) {
      listeners.push(listener);
      return () => {
        const i = listeners.indexOf(listener);
        if (i >= 0) {
          listeners.splice(i, 1);
        }
      };
    },
    stop() {
      for (const stop of running.values()) {
        stop();
      }
      running.clear();
      listeners.length = 0;
    },
  };

  function dispatch(msg: msg): void {
    const next = program.update(msg)(model);
    model = next.vs[0];
    pending.push(next.vs[1]);
    if (processing) {
      return;
    }
    processing = true;
    try {
      while (pending.length > 0) {
        const cmd = pending.shift()!;
        for (const effect of cmd.effects) {
          effect(dispatch);
        }
      }
      syncSubscriptions();
    } finally {
      processing = false;
    }
    for (const listener of listeners.slice()) {
      listener();
    }
  }

  /** Starts subscriptions the new model asks for and stops the ones it no longer does. */
  function syncSubscriptions(): void {
    const wanted = program.subscriptions(model);
    const keys = new Set<string>();
    for (const sub of wanted.subs) {
      keys.add(sub.key);
      if (!running.has(sub.key)) {
        running.set(sub.key, sub.start(dispatch));
      }
    }
    for (const [key, stop] of Array.from(running)) {
      if (!keys.has(key)) {
        stop();
        running.delete(key);
      }
    }
  }

  // Run the init command and start the initial subscriptions.
  pending.push(started.vs[1]);
  processing = true;
  try {
    while (pending.length > 0) {
      const cmd = pending.shift()!;
      for (const effect of cmd.effects) {
        effect(dispatch);
      }
    }
    syncSubscriptions();
  } finally {
    processing = false;
  }

  return store;
}
