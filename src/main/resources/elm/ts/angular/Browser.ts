// Elm's `Browser`, on Angular.
//
// The update loop is the same `Runtime.createStore` the other targets use. What Angular contributes
// is the component that owns the host element: `ElmViewComponent` patches its own DOM from the
// vnode tree whenever the store changes, and runs the patch outside Angular's zone so a stream of
// Elm messages does not trigger a change-detection pass per message.

import { Component, ElementRef, Input, NgZone, OnDestroy, OnInit, inject } from "@angular/core";
import { bootstrapApplication } from "@angular/platform-browser";
import { Cmd, cmdNone, List, subNone, toArray, Tuple2, tuple2, Unit, unit } from "./Kernel";
import { createStore, Program as RuntimeProgram, Store } from "./Runtime";
import { applicationRuntime, ApplicationSpec, UrlRequest } from "./Application";
import { Html } from "./Html";
import { patchInto } from "./Vdom";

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

/**
 * The Angular component that hosts a compiled Elm program. Drop it in a template as
 * `<elm-view [program]="myProgram" [flags]="myFlags" />`, or let `mount` create it for you.
 */
@Component({
  selector: "elm-view",
  standalone: true,
  template: "",
})
export class ElmViewComponent implements OnInit, OnDestroy {
  @Input({ required: true }) program!: Program<any, any, any>;
  @Input() flags: unknown = unit;

  private readonly host = inject(ElementRef<HTMLElement>);
  private readonly zone = inject(NgZone);
  private store: Store<any, any> | null = null;
  private unsubscribe: (() => void) | null = null;

  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      const store = createStore(this.program.runtime, this.flags);
      this.store = store;
      this.unsubscribe = store.subscribe(() => this.draw());
      this.draw();
    });
  }

  ngOnDestroy(): void {
    this.unsubscribe?.();
    this.store?.stop();
  }

  /** The running store, so surrounding Angular code can dispatch into the program. */
  get elmStore(): Store<any, any> | null {
    return this.store;
  }

  private draw(): void {
    const store = this.store;
    if (store === null) {
      return;
    }
    const page = this.program.render(store.getModel());
    if (page.title !== null) {
      window.document.title = page.title;
    }
    patchInto(this.host.nativeElement as Element, page.body, store.dispatch);
  }
}

let rootProgram: Program<any, any, any> | null = null;
let rootFlags: unknown = unit;

/**
 * The root component of an all-Elm app.
 *
 * It sits at the top level rather than inside `bootstrap` because Angular's ahead-of-time compiler
 * only compiles classes it can find statically — a component declared inside a function body is
 * silently dropped from the bundle.
 */
@Component({
  selector: "app-root",
  standalone: true,
  imports: [ElmViewComponent],
  template: '<elm-view [program]="program" [flags]="flags" />',
})
export class ElmAppComponent {
  readonly program = rootProgram!;
  readonly flags = rootFlags;
}

/**
 * Bootstraps an Angular application whose root is the compiled Elm program — what the generated
 * entry module calls when the whole app comes from Elm. An app that is only partly Elm skips this
 * and puts `<elm-view [program]="…" />` in a template of its own instead.
 */
export function bootstrap<flags, model, msg>(
  program: Program<flags, model, msg>,
  flags: flags,
): Promise<void> {
  rootProgram = program;
  rootFlags = flags;
  return bootstrapApplication(ElmAppComponent).then(() => undefined);
}

export { unit };
