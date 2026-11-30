# Elm Language Extensions (`generics`)

By default, this compiler is **100% standard Elm 0.19.1**. None of the features below are active unless you explicitly opt in.

This extension is designed to stay close to Elm's spirit of simplicity: **no user-defined typeclasses, no global magic, no category-theory jargon**. You only learn **three small concepts**:

1. **`#field`** — a typed reference to a record field (so you can read, update, rename, or configure fields safely).
2. **`derive`** — asks the compiler to write routine boilerplate for a type (JSON codecs, enums, defaults, record merging, tree walking, DB row decoders, forms, fuzzers).
3. **`Tea.Router`** — routes child component messages, updates, subscriptions, and views in The Elm Architecture without hand-written `case` boilerplate.

Everything compiles down to ordinary Elm before code generation (JS, WASM, JVM/Truffle).

---

## 1. Enabling the Extension

Add `"extensions": ["generics"]` to your `elm.json`:

```json
{
    "type": "application",
    "elm-version": "0.19.1",
    "extensions": ["generics"],
    ...
}
```

Or pass `--ext=generics` on the command line:

```bash
elm check --ext=generics src/Main.elm
elm make  --ext=generics src/Main.elm --output=app.js
elm test  --ext=generics test/MainTest.elm
```

When the flag is off, `#field`, `derive`, and `instance` are not enabled, and existing Elm code that uses `derive` or `instance` as ordinary variable names keeps working unchanged.

---

## 2. Field References (`#field`) & Variant Accessors (`Field`)

Writing `#age` gives you a typed `Field` value that knows the field's name, how to read it, and how to update it:

```elm
import Field exposing (Field)

-- #age has type: Field { r | age : a } a
-- It expands to: { name = "age", get = .age, set = \v r -> { r | age = v } }

increment : Field r Int -> r -> r
increment field record =
    Field.modify field (\n -> n + 1) record

olderUser =
    increment #age user
```

Because `#age` is checked by Elm's normal type checker, misspelling a field name or passing a `String` field to an `Int` function is a compile-time error.

### Useful helpers in `Field`

- `Field.modify #age (\n -> n + 1) user` — update a field with a function.
- `Field.compose #address #city` — reach into nested records.
- `derive Field.Table User` — build a record containing a `Field` for every field of `User` (useful for generic UI editors or tables).
- `Field.Variant` — a small helper (`{ preview, review }`) for updating data inside one branch of a custom type, composable with `#field` via `Field.variantField`:

```elm
equipVariant : Field.Variant ItemKind EquipStats
equipVariant =
    { preview = \k -> case k of
        Equipment stats -> Just stats
        _ -> Nothing
    , review = Equipment
    }

equipDamage =
    Field.variantField equipVariant #damage

boosted =
    equipDamage.modify (\d -> d + 2) itemKind
```

---

## 3. JSON Codecs & Builders (`Json.Codec` + `Json.Builder`)

Instead of writing matching `encode` and `decoder` functions by hand, derive a bidirectional codec once:

```elm
import Json.Builder as JB
import Json.Codec as JC

type alias User =
    { name : String
    , age : Int
    , bio : Maybe String
    }

userCodec : JC.CodecOf User
userCodec =
    derive JC.CodecOf User

jsonText =
    JB.encodeString 0 userCodec { name = "Ada", age = 36, bio = Nothing }

decoded =
    JB.decodeString userCodec jsonText
```

### Customizing fields with `Json.Builder`

Need a different JSON key, a default value, a legacy fallback key, or custom parsing? Turn the derived codec into a builder and tweak just the fields that differ:

```elm
userCodec : JC.CodecOf User
userCodec =
    derive JC.CodecOf User
        |> JB.toBuilder
        |> JB.rename #name "user_name"
        |> JB.fallbackKey #name "username"
        |> JB.optional #age 0
        |> JB.omitNothing #bio
        |> JB.mapSetter #name String.trim
        |> JB.build
```

Available builder steps:

| Helper | What it does |
| --- | --- |
| `JB.rename #f "key"` | Use `"key"` in JSON instead of the Elm field name |
| `JB.fallbackKey #f "old_key"` | Accept `"old_key"` when decoding old JSON |
| `JB.optional #f defaultVal` | Use `defaultVal` if the key is missing during decode |
| `JB.omit #f defaultVal` | Skip encoding the field; fill `defaultVal` on decode |
| `JB.omitNothing #f` | Omit a `Maybe` field when `Nothing`; decode missing/`null` as `Nothing` |
| `JB.omitWhen #f pred` | Omit a field during encoding when `pred value` is `True` |
| `JB.withCodec #f codec` | Use a custom `Json.Codec.Codec` for this field |
| `JB.withEncoder` / `JB.withDecoder` | Replace only encoding or only decoding for a field |
| `JB.mapGetter` / `JB.mapSetter` | Transform a field value before encoding or after decoding |
| `JB.extraEncode` / `JB.extraDecode` | Add extra JSON keys (such as `"version": 1`) not stored on the record |

### Dictionaries, custom types, and local overrides (`using [...]`)

- **Dictionaries**: `JC.stringDict valueCodec` and `JC.intDict valueCodec` encode/decode `Dict String v` and `Dict Int v` as JSON objects.
- **Custom types**: `derive JC.Codec MyUnion` works for custom types (including recursive ones). Adjust the JSON shape with `JC.withUnionConfig`:
  - `unwrapNewtype = True` — unwraps a single-constructor wrapper like `type Comment = Comment { ... }` straight to its inner JSON object.
  - `flattenRecordPayload = True` — merges a variant's tag and record fields into one flat JSON object (`{"t":"slider","min":0,"max":10}`).
- **Local overrides (`using [...]`)**: Whenever a record contains a custom type that needs special handling, pass its codec right at the `derive` site — no global setup required:

```elm
orderCodec : JC.CodecOf Order
orderCodec =
    derive JC.CodecOf Order using [ statusCodec, JC.stringDict JC.int ]
```

---

## 4. Composing TEA Apps (`Tea`)

In a multi-panel Elm app, parents often write repetitive wrapper constructors and `case` branches just to forward messages to child components. `Tea` removes that plumbing.

### Step 1: Register a child component once

In the child module, declare a `Tea.Component` instance (this is the **only** place `instance` is used in application code):

```elm
module Counter exposing (Model, Msg, init, update, view)

import Tea

type alias Model = { count : Int }
type Msg = Inc | Dec

instance Tea.Component Model where
    type Msg = Msg
    update = update
    subscriptions = \_ -> Sub.none
```

### Step 2: Derive a router in the parent

In the parent, let `Tea.MsgOf Model` generate the child-routing message type and derive a router:

```elm
module Main exposing (..)

import Counter
import Tea

type alias Model =
    { left : Counter.Model
    , right : Counter.Model
    , title : String
    }

type Msg
    = ResetAll
    | Child (Tea.MsgOf Model)

router : Tea.RouterOf Model Msg (Tea.MsgOf Model)
router =
    derive Tea.Router Model
        |> Tea.mount Child

update : Msg -> Model -> ( Model, Cmd Msg )
update msg model =
    case msg of
        ResetAll ->
            ( { model | left = Counter.init, right = Counter.init }, Cmd.none )

        Child sub ->
            Tea.update router sub model

view : Model -> Html Msg
view model =
    div []
        [ Tea.view router #left Counter.view model
        , Tea.view router #right Counter.view model
        ]
```

Plain fields like `title : String` are ignored automatically. Dynamic collections (`Dict k Child.Model`, `Maybe Child.Model`, `List Child.Model`) are routed automatically too.

### Customizing child wiring

Turn a router into a builder to hook into a child's lifecycle without losing automatic routing:

- `Tea.after #left (\m -> ...)` — run parent logic after a child updates.
- `Tea.withOut #picker Picker.component handleOutMsg` — connect a child that returns `( model, Cmd msg, Maybe outMsg )`.
- `Tea.withContext #editor Editor.component (\model -> ctx)` — pass read-only parent context into a child's `update` and `subscriptions`.
- `derive Tea.ExplicitRouter ( Model, Msg )` — prefer writing your own `type Msg = LeftMsg Counter.Msg | RightMsg Counter.Msg`? Use `Tea.ExplicitRouter` (works on both record models and page-union models).

---

## 5. Built-In Generic Libraries

Every built-in generic library follows the exact same pattern:

1. Import the module.
2. Call `derive ... MyType` (optionally with `using [ ... ]` for custom types).
3. Use ordinary Elm functions on the result.

| Module | What it does | Example |
| --- | --- | --- |
| **`Enum`** | Lists, string conversion, `next`, $O(1)$ lookup `Table` for simple enums; `TagName` for constructor names on any union | `derive Enum.Enum Color`<br>`derive Enum.TagName Layout` |
| **`Default`** | Zero/empty default value for any record (`0`, `""`, `False`, `Nothing`, `[]`, `Dict.empty`) | `Default.value (derive Default.Default Settings)` |
| **`Merge`** | Field-by-field record merging (`Merger`) and numeric record averaging (`Average`) | `Merge.merge (derive Merge.Merger CellStyle)`<br>`Merge.average (derive Merge.Average Snapshot)` |
| **`Record`** | Inspect or transform records whose fields all share the same type (`keys`, `values`, `toPairs`, `mapValues`, `fromDict`) | `Record.toPairs (derive Record.Table Palette) p` |
| **`Walk`** | Traverse and rewrite recursive trees / syntax trees (`children`, `descend`, `transform`, `rewrite`, `allNodes`) | `Walk.transform (derive Walk.Walker Expr) step ast` |
| **`Kv.Codec`** | Parse and format `key=value` config text with builder modifiers (`rename`, `optional`, `omit`, `withCodec`) | `derive Kv.Codec.CodecOf Settings` |
| **`Form.Editor`** | Generate HTML forms for records with builder modifiers (`label`, `placeholder`, `range`, `intRange`, `color`, `textarea`, `select`, `hide`, `withWidget`) | `derive Form.Editor.EditorOf Form` |
| **`Db.Generic`** | Positional SQL `Db.RowDecoder` for records (keeps `Db` itself 100% standard Elm) | `Db.Generic.toRowDecoder (derive Db.Generic.RowDecoder Row)` |
| **`Fuzz.Generic`** | `Fuzz.Fuzzer` generator for records and custom types in tests (keeps `Fuzz` itself 100% standard Elm) | `Fuzz.Generic.toFuzzer (derive Fuzz.Generic.Fuzzer User)` |

---

## 6. Keeping It Simple (What Is Intentionally Restricted)

To prevent projects from drifting away from Elm's readability and simplicity:

- **No user-defined `protocol` declarations.** Generic derivations are built into the standard library (like Elm's built-in `number` and `comparable`). Application code only *uses* `derive`.
- **No global `instance` declarations except `Tea.Component`.** When a record contains a custom type, pass the custom behavior right where you call `derive` using `using [ ... ]`. Everything stays local and easy to trace.
- **No exposed derivation plumbing.** Internal compiler hooks are hidden from every library's public API so docs and autocomplete stay small and focused.

*(Compiler maintainers: new generic standard-library modules can still be added in pure Elm under `src/main/elm/lib/` and registered in `BundledLibs.GENERIC_KNOWN` without changing the compiler.)*
