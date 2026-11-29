# Divergences & Language Extensions

This implementation supports stock **Elm 0.19.1** by default, plus two layers of deliberate
divergences:

1. **Opt-in extensions (behind `--ext=generics` or `"extensions": ["generics"]` in `elm.json`)** —
   first-class typed field lenses (`#field`), type-level record field maps (`Fields f r`), an open
   `protocol` / `instance` / `derive` system, generic JSON codecs with statically typed builders,
   runtime setter maps, and generic TEA composition (`Tea.Component`, `Tea.MsgOf`, `Tea.Router`,
   `Tea.ExplicitRouter`, `Tea.ComponentWithOut`).
2. **Small always-on supersets** — ergonomic relaxations of stock Elm 0.19.1 that remain backwards
   compatible with existing Elm code.

All opt-in extensions elaborate to **100% standard Elm AST** in a single post-inference pass
([`GenericElaborator`](../src/main/java/pl/matsuo/elm/generics/GenericElaborator.java)), so every
backend (**Truffle JIT, Bytecode VM, JavaScript, TypeScript, and WebAssembly**) supports them
uniformly with zero runtime reflection or unsafe casts.

---

## 1. Enabling Opt-In Extensions (`--ext=generics`)

Extensions are **off by default** (`Extensions.STANDARD`). When disabled, identifiers such as
`protocol`, `instance`, and `derive` remain ordinary Elm variable names, and using `#field` or a
`protocol`/`instance` declaration produces a clear error pointing to the flag.

### CLI

Pass `--ext=generics` (or `--ext=all`) to any frontend command:

```sh
elm check  Main.elm --ext=generics
elm run    Main.elm --ext=generics
elm make   Main.elm --ext=generics -o app.html
elm js     Main.elm --ext=generics
elm ts     Main.elm --ext=generics -o web --framework react
elm wasm   Main.elm --ext=generics -o app.wasm
elm format Main.elm --ext=generics --write
elm expand Main.elm --ext=generics              # inspect elaborated plain Elm
```

### Project configuration (`elm.json`)

Add an `"extensions"` array to an application's `elm.json`:

```json
{
    "type": "application",
    "elm-version": "0.19.1",
    "extensions": ["generics"],
    "source-directories": ["src"],
    "dependencies": { "direct": {}, "indirect": {} },
    "test-dependencies": { "direct": {}, "indirect": {} }
}
```

Commands invoked with `--project` pick up `"extensions"` automatically and union it with any CLI
`--ext` flag.

### Inspecting generated Elm (`elm expand`)

Because elaboration happens in memory (avoiding stale generated files on disk and keeping `check`,
`run`, `test`, and `make` always in sync), you can inspect or export the exact elaborated standard
Elm code at any time with:

```sh
elm expand src/Main.elm src/Panel.elm --ext=generics
```

The output is formatted via [`Formatter`](../src/main/java/pl/matsuo/elm/fmt/Formatter.java) and is
valid stock Elm 0.19.1 (parsable without `--ext=generics`).

---

## 2. Pipeline Overview

```
Elm source (+ Extensions)
  │  Lexer + Parser          (#field, protocol, instance, derive ... using [...])
  ├─ Extended AST
  │  types/Infer             • Expands Fields f r, Tea.Msg, Tea.MsgOf, Tea.SlotsOf
  │                          • Types #field and scopes protocol/instance per module
  │                          • Synthesizes & type-checks derive via Deriver
  │  generics/GenericElaborator
  │                          • Lowers #field, derive, instance, protocol, synthesized unions
  ├─ 100% Standard Elm AST   (inspectable via `elm expand`)
  └─ All backends unchanged  (Truffle JIT, Bytecode VM, JS, TypeScript, WASM)
```

---

## 3. Core Language Primitives (`--ext=generics`)

Rather than hardcoding JSON or TEA into the compiler, four orthogonal primitives power every
generic feature.

### 3.1 Named Field Lenses (`#field`)

Dual to Elm's row-polymorphic getter `.field : { r | field : a } -> a`, `#field` constructs a
row-polymorphic named lens carrying the field's name, getter, and setter:

```elm
-- Bundled in `Field` (src/main/elm/lib/Field.elm):
type alias Field record value =
    { name : String
    , get : record -> value
    , set : value -> record -> record
    }

-- `#age` has inferred type:
#age : Field { r | age : a } a
```

`#age` elaborates directly to `{ name = "age", get = \gen_r -> gen_r.age, set = \gen_v gen_r -> { gen_r | age = gen_v } }`.
The [`Field`](../src/main/elm/lib/Field.elm) module adds `compose`, `modify`, `mapGet`, and `mapSet`.

### 3.2 Type-Level Record Field Map (`Fields f r`)

When `r` resolves to a closed record `{ k1 : T1, k2 : T2, ... }`, `Fields f r` expands during type
inference to `{ k1 : f r T1, k2 : f r T2, ... }`. This keeps user-facing annotations to a single
type parameter (such as `Json.Codec.CodecOf User` or `Fields Field User`) while preserving exact
per-field types for row-polymorphic `#field` updates.

### 3.3 Open Protocols & Instances (`protocol` / `instance`)

A `protocol` declares a type-generic feature in pure Elm, specifying:
- optional **associated types** (`type Msg`) and **member signatures**, and/or
- optional **structural derivation hooks** for records, builder-records, custom types
  (`variant0`..`variant8`), and recursion (`lazy`).

Omitting a hook **statically forbids** deriving that shape — which is how features restricted to a
subset of types (such as nullary enums or flat records) are expressed without compiler changes.

```elm
-- Direct structural protocol:
protocol Show a where
    recordStart  = recordStart_
    recordField  = recordField_
    recordFinish = recordFinish_

instance Show Int    = String.fromInt
instance Show String = \s -> "'" ++ s ++ "'"

-- Member + associated-type protocol:
protocol Component model where
    type Msg
    update        : Msg -> model -> ( model, Cmd Msg )
    subscriptions : model -> Sub Msg
```

`protocol` and `instance` are contextual top-level declarations (scoped by module imports; local
instances take precedence over imported ones).

### 3.4 Type-Directed Synthesis (`derive Protocol Type [using [...]]`)

Synthesizes an instance of `Protocol` for `Type` at compile time:

```elm
derive Json.Codec.CodecOf User
derive Json.Codec.Codec (Page a) using [ itemCodec ]
derive Tea.Router Model
```

Resolution order for each (sub-)type `T`:
1. **`using [...]` override** — matched by inferred type `Protocol T` (supports local overrides and
   polymorphic functions over type variables like `Page a`).
2. **Active recursion guard** — emits `Protocol.lazy (\() -> ...)` for recursive types, or a
   compile-time error if the protocol has no `lazy` hook.
3. **In-scope `instance`** — local module, direct imports, or canonical default instances in the
   protocol's defining module (concrete matches beat parameterized matches like `List a`).
4. **Structural derivation** — closed records (direct or builder-capable) or custom types (unions).
5. **Compile-time error** — reports the exact field/variant path and suggests adding an `instance`
   or `using [...]` override.

---

## 4. Bundled Generic Libraries

All bundled generic modules live under `src/main/elm/lib/` in pure Elm and are auto-resolved by
[`BundledLibs`](../src/main/java/pl/matsuo/elm/interp/BundledLibs.java) whenever `--ext=generics`
is active.

### 4.1 Statically Typed Field & Setter Maps (`Field.Table`, `Json.SetterMap`)

Two complementary representations for a record `User = { id : Int, name : String, active : Bool }`:

- **Compile-time heterogeneous field table (`Fields Field User`)** — statically checked per field:
  ```elm
  import Field exposing (Field)

  userFields : Fields Field User
  userFields =
      derive Field.Table User

  renamed =
      userFields.name.set "Grace" user   -- passing an Int is a compile error
  ```
- **Runtime `Dict String` setter map (`Json.SetterMap`)** — applies dynamic JSON keys safely:
  ```elm
  import Json.SetterMap as SM

  userSetters : SM.SetterMap User
  userSetters =
      derive SM.SetterMap User

  -- Apply one key or a whole JSON object patch:
  patched = SM.applyField "id" (E.int 99) userSetters user
  merged  = SM.applyObject jsonObj userSetters user
  ```
  Supports `toDict`, `keys`, `applyField`, `applyObject`, `withField`, `rename`, and `remove`.

### 4.2 Generic JSON Codecs & Customizable Builders (`Json.Codec`, `Json.Builder`)

Default bidirectional serialization and deserialization for primitives, `List`, `Maybe`, `Result`,
`Dict`, `Set`, `Array`, tuples, records, nested types, recursive types, and custom types:

```elm
import Json.Builder as JB
import Json.Codec as JC

type alias User =
    { id : Int, name : String, age : Int, role : String }

defaultCodec : JC.CodecOf User
defaultCodec =
    derive JC.CodecOf User

-- Transform the default codec into a builder and customize specific properties:
customCodec : JC.CodecOf User
customCodec =
    defaultCodec
        |> JB.toBuilder
        |> JB.rename #name "full_name"
        |> JB.withGetter #name (\u -> String.toUpper u.name)
        |> JB.withSetter #name (\v u -> { u | name = String.trim v })
        |> JB.withCodec #age stringIntCodec
        |> JB.omit #role "guest"
        |> JB.extraEncode "greeting" (\u -> E.string ("Hi " ++ u.name))
        |> JB.extraDecode "bonusId" D.int (\b u -> { u | id = u.id + b })
        |> JB.build
```

- Every `#field` modifier (`rename`, `withCodec`, `withEncoder`, `withDecoder`, `withGetter`,
  `withSetter`, `mapGetter`, `mapSetter`, `optional`, `omit`, `omitEncode`, `include`, `modify`) is
  checked at compile time for both field existence and exact field type.
- Builders are infinitely composable: `customCodec |> JB.toBuilder |> JB.include #role |> JB.build`.
- Standalone one-way protocols **`JC.EncoderOf`** and **`JC.DecoderOf`** are available for
  encode-only or decode-only DTOs.
- Custom types default to `{ "$tag": "Member", "$args": [ 7 ] }` and can be customized with
  `JC.withUnionConfig` (`tagField`, `argsField`, `nullaryAsString`, `renameTag`, `unwrapNewtype`,
  `flattenRecordPayload`).
- **Additional wire-format modifiers (`Json.Builder` & `Json.Codec`)**:
  - `JB.fallbackKey #field "legacyKey"` — falls back to one or more legacy JSON keys on decode.
  - `JB.omitNothing #field` / `JB.omitWhen #field pred` — omits the key on encode when `Nothing` (or predicate holds) and defaults missing keys to `Nothing` on decode.
  - `JC.stringDict valCodec` / `JC.intDict valCodec` — JSON-object-encoded `Dict String v` / `Dict Int v`.
  - `unwrapNewtype = True` — unwraps single-constructor, 1-arg unions (`type Comment = Comment { ... }`) directly to their payload JSON.
  - `flattenRecordPayload = True` — internally-tagged named-field unions (`{"t":"slider","min":0,"max":1}`).

### 4.3 Generic TEA Composition (`Tea`)

Eliminates mechanical `Msg` wrapper constructors, `case` routing, `Html.map`, `Cmd.map`, and
`Sub.map` boilerplate in multi-panel Elm applications while preserving pure TEA semantics (single
`Model`, time-travel debugger, serialization).

#### Child component registration
```elm
module Panel exposing (Model, Msg(..), init, update, view, subscriptions)
import Tea

instance Tea.Component Model where
    type Msg = Msg
    update = update
    subscriptions = subscriptions
```

Built-in container instances in [`Tea.elm`](../src/main/elm/lib/Tea.elm) automatically support
dynamic keyed panels (`Dict comparable child`), indexed lists (`List child`), and optional panels
(`Maybe child`), matching only when the inner `child` type itself has a `Tea.Component` instance.

#### Default routing via `Tea.MsgOf` (zero wrapper constructors)
```elm
type alias Model =
    { left : Panel.Model
    , right : Panel.Model
    , picker : Picker.Model
    , title : String              -- plain parent state: automatically skipped by router
    }

type Msg
    = SetTitle String
    | Child (Tea.MsgOf Model)     -- one constructor covers all child components

router : Tea.RouterOf Model Msg
router =
    derive Tea.Router Model
        |> Tea.mount Child
        |> Tea.toBuilder
        |> Tea.afterWith #left
            (\slots subMsg model ->
                case subMsg of
                    Panel.Inc ->
                        Tea.dispatchSlot slots #right Panel.Inc
                            { model | title = "synced" }

                    _ ->
                        ( model, Cmd.none )
            )
        |> Tea.withOut #picker Picker.componentWithOut
            (\outMsg model ->
                case outMsg of
                    Picker.Selected s -> ( { model | title = s }, Cmd.none )
                    Picker.Cleared    -> ( { model | title = "" }, Cmd.none )
            )
        |> Tea.build
```

Wire `update`, `subscriptions`, and `view` with `Tea.update`, `Tea.subscriptions`, `Tea.view`,
`Tea.viewUnion`, and `Tea.initSlot`. `Tea.Router` also works on sum-type models
(`type Doc = Primary Panel.Model | Secondary Panel.Model`).

#### Optional explicit `Msg` mapping (`Tea.ExplicitRouter`)
If you prefer explicit constructors in `Msg` (`Left Panel.Msg | Right Panel.Msg | SetTitle String`),
`Tea.ExplicitRouter` supports both closed record models and custom union models (matching variants
by constructor name or uniquely by child `Msg` type), with `Tea.explicitView` and
`Tea.explicitViewUnion`:

```elm
router : Tea.ExplicitRouterOf Model Msg
router =
    derive Tea.ExplicitRouter ( Model, Msg )
        |> Tea.toExplicitBuilder
        |> Tea.afterExplicit #right (\_ m -> ( { m | note = "updated" }, Cmd.none ))
        |> Tea.buildExplicit

update : Msg -> Model -> ( Model, Cmd Msg )
update =
    Tea.updateWith router fallbackUpdate
```

#### `OutMsg` and Context-Reading Child Components (`Tea.ComponentWithOut`, `Tea.ComponentWithContext`)
- Children returning `( model, Cmd msg, Maybe outMsg )` expose a `Tea.ComponentWithOut model msg outMsg`
  record, register a default `Tea.Component` via `Tea.ignoreOut`, and attach parent handlers via
  `Tea.withOut` / `Tea.withOutExplicit` (running the child's `update` once and batching both `Cmd`s).
- Children reading parent-supplied context (`ctx -> msg -> model -> ( model, Cmd msg )`) expose a
  `Tea.ComponentWithContext ctx model msg` record and attach via `Tea.withContext` /
  `Tea.withContextExplicit`.

### 4.4 `Enum`, Dense `Enum.Table`, and Payload `Enum.TagName`

[`Enum.elm`](../src/main/elm/lib/Enum.elm) provides:
- **`Enum a`** (nullary custom types only): `all`, `size`, `index`, `fromIndex`, `toString`,
  `fromString`, `fromStringLower`, `fromBy`, `next`.
- **`Enum.Table a v`**: $O(1)$ `Array`-backed total lookup tables (`table`, `get`, `set`,
  `mapTable`, `toList`).
- **`Enum.TagName a`**: works on **any** custom type (0–8 payload args, ignoring payload types via
  `variantArgs = ignore`) to derive `tagName : a -> String` and `tagIndex : a -> Int`.

### 4.5 Additional Bundled Generic Protocols

All built purely in Elm on top of the same `protocol` / `instance` / `derive` / `#field` primitives
and auto-resolved whenever `--ext=generics` is enabled:

| Library | Protocol / API | Purpose |
|---|---|---|
| [`Default.elm`](../src/main/elm/lib/Default.elm) | `derive Default.Default R` | Zero/empty default values for records (`Default.value`). |
| [`Db/Generic.elm`](../src/main/elm/lib/Db/Generic.elm) | `derive Db.Generic.RowDecoder R` | Positional SQL `Db.RowDecoder` for records (`Int`, `Float`, `String`, `Bool`, `Maybe`). |
| [`Kv/Codec.elm`](../src/main/elm/lib/Kv/Codec.elm) | `derive Kv.Codec.CodecOf R` | Builder-capable `key=value` line config codec (`parse`, `format`, `rename`, `optional`, `omit`). |
| [`Form/Editor.elm`](../src/main/elm/lib/Form/Editor.elm) | `derive Form.Editor.EditorOf R` | Declarative builder-style HTML record form/inspector (`label`, `range`, `intRange`, `color`, `textarea`, `select`, `hide`, `view`). |
| [`Combine.elm`](../src/main/elm/lib/Combine.elm) | `derive Combine.Semigroup R`, `derive Combine.Average R` | Field-by-field record merging (`combine`, right-biased `Maybe` override) and numeric record averaging (`average`). |
| [`Fuzz/Generic.elm`](../src/main/elm/lib/Fuzz/Generic.elm) | `derive Fuzz.Generic.Fuzzer T` | Generic `Fuzz.Fuzzer` derivation for records and custom unions. |
| [`Record.elm`](../src/main/elm/lib/Record.elm) | `derive Record.Table R` | Homogeneous record reflection (`keys`, `values`, `toPairs`, `mapValues`, `fromDict`); statically rejects mixed-type records. |
| [`Prism.elm`](../src/main/elm/lib/Prism.elm) | `Prism s a`, `Prism.composeField` | First-class union prisms composing cleanly with `#field` lenses. |
| [`Uniplate.elm`](../src/main/elm/lib/Uniplate.elm) | `derive Uniplate.Plate Expr` | Generic recursive AST traversal & rewriting (`children`, `descend`, `transform`, `transformTopDown`, `rewrite`, `universe`). |

---

## 5. Always-On Supersets of Stock Elm 0.19.1

Independent of `--ext=generics`, this toolchain also accepts a small set of backwards-compatible
supersets (see also [language-coverage.md](language-coverage.md#beyond-stock-elm)):

| Superset | Stock Elm 0.19.1 | Here |
|---|---|---|
| `type` / `type alias` inside `let` | Forbidden | Allowed; constructors scope to the `let` block. |
| Non-local record-update base | Bare local variable only (`{ r \| x = 1 }`) | Any record expression (`{ Chart.defaults \| width = 800 }`, `{ model.cfg \| x = 1 }`), desugared in the parser. |
| User-defined infix operators in app code | Restricted to packages | Allowed in application modules (`(+++) a b = ...`, `infix left 6 (+++) = ...`). |
| Extra `Char` predicates | Not in `elm/core` | `Char.isSpace`, `Char.isPunctuation`, `Char.isControl`. |
| Bundled toolchain libraries | Separate packages | Built-in pure/runtime libraries (`Posix`, `Bash`, `Awk`, `M4`, `Csv`, `Bytes`, `Server`, `Db`, `Backend`, `Site`, `Build`, `Test`/`Expect`/`Fuzz`, `*.Extra`); see [libraries.md](libraries.md). |
