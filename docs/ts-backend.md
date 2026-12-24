# The TypeScript / front-end-framework backend

This backend compiles Elm into **TypeScript (or JavaScript) for an existing web framework**. Unlike `elm make` — which outputs a standalone bundle with its own virtual DOM — `elm ts` writes a clean Vite project of `.ts` modules that renders through **React**, **Mithril**, or **Angular**.

```sh
elm ts Main.elm -o web                      # a React + TypeScript + Vite project
elm ts --project . -o web                   # an elm.json project, dependencies included
elm ts Main.elm -o web --framework mithril  # the same app, rendered by Mithril
elm ts Main.elm -o web --lang js            # plain JavaScript application modules
elm ts Main.elm --project . -o web --main Main   # pick the entry when a project has several `main`s
cd web && npm install && npm run dev
```

## One compiler, two options — not three compilers

The three framework targets share almost everything. Translating Elm custom types, records, pattern matching, currying, `let`/`case`, and standard library modules is identical no matter which UI framework renders the page. Instead of maintaining three separate compilers, one compiler takes two independent options:

| Option | Values | What it changes |
|---|---|---|
| `--lang` | `ts` (default), `js` | Only [`TsPrinter`](../src/main/java/pl/matsuo/elm/codegen/ts/TsPrinter.java): prints or omits TypeScript type annotations, aliases, type-only imports, and `as` casts. |
| `--framework` | `react` (default), `mithril`, `angular` | Only which runtime files and starter template are copied into the output project. |

Because `Html.div attrs kids` is just a regular Elm function call, `TsCompiler` stays completely framework-agnostic. A [`FrameworkTarget`](../src/main/java/pl/matsuo/elm/codegen/ts/FrameworkTarget.java) only selects the runtime implementation and npm dependencies.

This guarantee is enforced by `TsBackendTest.sameAppCodeForEveryFramework`, which compiles the same program for React, Mithril, and Angular and verifies that the generated application modules are byte-for-byte identical.

## Pipeline

```
Elm source
  │  Parser                     (shared with every backend)
  ├─ Module AST
  │  types/Infer                (shared) — the type check runs before codegen
  │
  │  TsCompiler                 framework-neutral: declarations, expressions, patterns, imports
  ├─ TsAst  (a typed TypeScript tree)
  │
  │  TsPrinter(lang)            prints, or erases the types
  ├─ src/<Module/Path>.ts
  │
  │  TsProject + FrameworkTarget
  └─ a Vite project: src/elm/<runtime>, package.json, tsconfig.json, index.html, entry module
```

## Value model

Identical at runtime to the `js` backend's kernel, so the two are differential-testable against each
other and against the interpreter. The win is that this model happens to type cleanly:

| Elm | Runtime representation | TypeScript type |
|---|---|---|
| `Int`, `Float` | `number` | `number` |
| `String` | `string` | `string` |
| `Bool` | `boolean` | `boolean` |
| `Char` | `{$:'Char', c}` | `Char` |
| `List a` | nil/cons cells | `{$:'[]'} \| {$:'::', a: A, b: List<A>}` |
| `( a, b )` | `{$:'#', vs}` | `Tuple2<A, B>` |
| `{ x : Int }` | plain object | `{ x: number }` |
| `{ r \| x : Int }` | plain object | `$r & { x: number }` |
| `type T = A Int \| B` | `{$:'A', _:[n]}` | `{$:'A', _:[number]} \| {$:'B', _:[]}` |
| `a -> b -> c` | curried arrows | `(a: A) => (b: B) => C` |

Because the tag lives in `$` and the payload in a **tuple**-typed `_`, a `case` over a custom type
compiles to `switch (v.$)` — exactly the shape TypeScript narrows a discriminated union on. Inside
`case "Just":` the payload `v._[0]` is *checked* against the constructor's declared argument type
rather than cast.

Elm type variables become `$`-prefixed TypeScript generics (`$msg`, `$a`). Elm identifiers cannot
contain `$`, so a program with both `type Msg` and `view : Model -> Html msg` — the normal case —
cannot collide.

Each generated module also **exports its constructors** (`export const Increment`,
`export function Circle(r: number)`). Compiled code builds those values inline and never calls them,
but without them, TypeScript written alongside the generated app would have no way to make a `Msg`.

## The Elm Architecture

Kept, not dissolved. [`Runtime.ts`](../src/main/resources/elm/ts/core/Runtime.ts) holds the update
loop, the command queue and the subscription bookkeeping, and contains no framework code at all.
Each target is then a few lines that subscribe to that store:

- **React** — `useSyncExternalStore`, and a dispatch context. Views build real React elements, so
  reconciliation, keys and DevTools work normally. An element with no event handlers becomes a plain
  `createElement`; only handler-bearing elements pay for a component wrapper that reads the context.
  `Html.map` is a context provider that wraps every message in `f`.
- **Mithril** — real Mithril vnodes. Mithril has no context, so each element keeps its
  message-mapping in a small mutable cell its handlers read at event time, and `Html.map` walks the
  subtree composing into every cell it finds.
- **Angular** — the one target that cannot produce native framework nodes: Angular renders from
  templates compiled ahead of time, and an Elm `view` is an arbitrary function, so there is no
  template to compile. It builds the neutral vnode tree from
  [`Vdom.ts`](../src/main/resources/elm/ts/core/Vdom.ts) and an `<elm-view>` component patches its
  own DOM from it, outside Angular's zone. Angular still owns the application shell — bootstrapping,
  DI, routing and any hand-written components around the view.

All three are verified to render the same app and respond to the same clicks identically.

## The runtime

All 208 functions the type checker knows about are implemented, in 36 modules under
`src/main/resources/elm/ts/`:

| | |
|---|---|
| **Value language** | `Kernel`, `Basics`, `List`, `String`, `Char`, `Maybe`, `Result`, `Tuple`, `Debug`, `Bitwise` |
| **Collections** | `Dict`, `Set`, `Array` — sorted association arrays, so `toList`/`keys`/`foldl` come out in key order as Elm guarantees |
| **Effects** | `Task` (a *lazy* promise of a `Result`), `Process`, `Http` (over `fetch`), `Json.Decode`/`Json.Encode`, `Time`, `Random` (elm/random's PCG, so a seeded generator reproduces across backends), `Url`, `Storage` |
| **Program** | `Runtime` (the update loop), `Application` (URL routing and link interception), `Platform.Cmd`/`Sub`, `Browser.Navigation`/`Dom`/`Events` |
| **View** | `Html` + `Html.Attributes`/`Events`, `Svg` + `Svg.Attributes`, `Vdom` |

`Browser.sandbox`, `element`, `document` and `application` all work on all three targets.

## Where TypeScript cannot follow Elm

Elm's inference is stronger in the direction that matters for compiled output: it solves for a type
variable from *any* use of it, while TypeScript fixes a call's type arguments at the first
application and never revisits them. Two consequences shape the generated code:

- **Type variables are bound at the curry level that first needs them.** `andMap : Decoder a ->
  Decoder (a -> b) -> Decoder b` becomes `andMap<$a>(d: Decoder<$a>): <$b>(f: Decoder<($a) => $b>)
  => Decoder<$b>`. Binding both up front — the obvious translation — makes TypeScript resolve `$b`
  where it cannot be known, and every call in an Elm decoder pipeline comes back as
  `Decoder<unknown>`.
- **Each declaration asserts the type its Elm annotation gives it.** Where TypeScript's reckoning
  still comes out wider than Elm's, the body carries an `as` to the declared type. The assertion is
  confined to the declaration boundary: every expression inside is still checked against its
  neighbours, the signature the rest of the program sees stays exact, and TypeScript still rejects a
  cast between genuinely unrelated types.

Even so, very generic Elm code can occasionally trigger TypeScript warnings that Elm itself already proved safe. Because Elm has already type-checked your program, **`npm run build` runs `vite build` directly, while `npm run typecheck` is a separate optional check.** Ordinary app code passes `tsc --strict` cleanly, and the test suite verifies this for generated projects.

## What is not done yet

- The arity fast path (`F2`/`A2` — a saturated two-argument call jumping straight to an uncurried
  body) that the `js` backend has is not implemented here; every application is curried.
- Un-annotated `let`-bound function parameters are emitted as `any`. Top-level annotations, which
  Elm style supplies, give real types; feeding `types/Infer` results in would close the gap.
- `Html.Keyed`, `Html.Lazy`, `Svg.Keyed`/`Lazy`, `File` and WebGL have no runtime yet.
- `Process.kill` cancels a sleeping process, but a spawned task blocked on something else runs to
  completion.

## Toolchain notes

- `--lang js` erases the types from the *application* modules. The runtime under `src/elm/` stays
  TypeScript, which Vite compiles either way.
- Two generated paths that differ only by case are rejected rather than silently overwriting one
  another on Windows and macOS — which is how `src/main.ts` would have quietly replaced the module
  compiled from `Main.elm`.
- Editing only a bundled runtime resource needs `./mvnw process-resources` before `elm.sh` picks it
  up; `elm.sh` only rebuilds when Java sources change.
