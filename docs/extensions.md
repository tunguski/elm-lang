# Extensions Overview (`generics`)

By default, `elm-lang` is **100% standard Elm 0.19.1**. None of the features described in this section are active unless you explicitly opt in.

The `generics` extension removes the most repetitive boilerplate in real Elm applications — JSON encoders/decoders, TEA message routing, enum tables, record defaults and merging, recursive AST traversals, SQL row decoders, HTML forms, and test fuzzers — while staying faithful to Elm's simplicity.

---

## 1. Enabling the Extension

### Per Project (`elm.json`)

Add `"extensions": ["generics"]` to your `elm.json`:

```json
{
    "type": "application",
    "source-directories": ["src"],
    "elm-version": "0.19.1",
    "extensions": ["generics"],
    "dependencies": {
        "direct": {
            "elm/browser": "1.0.2",
            "elm/core": "1.0.5",
            "elm/html": "1.0.0",
            "elm/json": "1.1.4"
        },
        "indirect": {
            "elm/virtual-dom": "1.0.5"
        }
    }
}
```

### Per Command (`--ext=generics`)

Pass `--ext=generics` to any CLI command (`check`, `make`, `js`, `ts`, `wasm`, `run`, `test`, `script`, `server`, `expand`, `lsp`):

```bash
elm check  --ext=generics src/Main.elm
elm make   --ext=generics src/Main.elm -o app.html --optimize
elm test   --ext=generics test/MainTest.elm
elm expand --ext=generics src/Main.elm
```

When the flag is off, `derive` and `instance` remain ordinary lowercase identifiers, so existing Elm 0.19.1 code and packages are never broken.

---

## 2. The Three Concepts You Need

Everything in the extension is built on just **three small ideas**:

1. **`#field`** — a typed, compile-time-checked handle to a record field (`{ name, get, set }`). Used for lens updates, JSON field customization, form configuration, and TEA slot selection.
2. **`derive`** — asks the compiler to synthesize routine boilerplate for a record or custom type (for example `derive Json.Codec.CodecOf User` or `derive Enum.Enum Color`), returning an ordinary Elm value.
3. **`Tea.Router`** — routes messages, updates, subscriptions, and views between parent and child components in The Elm Architecture using a single `instance Tea.Component Model` registration in each child.

---

## 3. All Extensions & Libraries

Each extension has its own in-depth guide covering every option, modifier, edge case, and multiple worked examples:

| Extension | Module(s) | What it eliminates | Deep-dive guide |
| --- | --- | --- | --- |
| **Fields & Variants** | `Field` | Manual `{ r \| f = ... }` updaters, nested record setters, union `case` boilerplate | [Fields & Variants](ext-fields.md) |
| **JSON Codecs** | `Json.Codec`, `Json.Builder` | Matching `encode` / `decoder` functions, key renames, fallback keys, `Maybe` omission, tagged unions | [JSON Codecs & Builders](ext-json.md) |
| **TEA Routing** | `Tea` | Parent `Msg` wrapper constructors, forwarding `case` branches, `Cmd.map` / `Sub.map` / `Html.map` | [TEA Component Routing](ext-tea.md) |
| **Enums & Tags** | `Enum` | `all`, `toString`/`fromString`, cyclic `next`, fast lookup tables, constructor tag names on any union | [Enums, Tables & Tags](ext-enums.md) |
| **Defaults** | `Default` | Hand-written zero/empty record literals (`0`, `""`, `False`, `Nothing`, `[]`, `Dict.empty`) | [Record Defaults](ext-defaults.md) |
| **Merging & Averaging** | `Merge` | Field-by-field record overlays (`mergeStyle`, config layering) and numeric record averaging | [Merging & Averaging](ext-merge.md) |
| **Homogeneous Records** | `Record` | Manually listing all fields of same-typed records (palettes, borders, i18n tables) | [Homogeneous Records](ext-records.md) |
| **Tree Walking** | `Walk` | Manual recursive AST/tree traversals, bottom-up/top-down transforms, fixed-point rewrites | [Tree & AST Walking](ext-walk.md) |
| **Key=Value Configs** | `Kv.Codec` | Hand-written `key=value` config parsers and formatters | [Key=Value Configs](ext-kv.md) |
| **HTML Forms** | `Form.Editor` | Repetitive per-field form inputs, sliders, color pickers, selects, and textareas | [HTML Form Editors](ext-forms.md) |
| **SQL Row Decoders** | `Db.Generic` | Repetitive `Db.row ... \|> Db.andMap ...` positional column decoders | [SQL Row Decoders](ext-db.md) |
| **Test Fuzzers** | `Fuzz.Generic` | Hand-written `Fuzz.Fuzzer` generators for records and custom types in `elm test` | [Generic Test Fuzzers](ext-fuzz.md) |

---

## 4. Local Overrides with `using [...]`

Whenever a type you are deriving contains a nested custom type or needs non-default behavior for a specific inner type, pass the override **locally** with `using [ ... ]`:

```elm
orderCodec : JC.CodecOf Order
orderCodec =
    derive JC.CodecOf Order
        using
            [ statusCodec
            , JC.stringDict JC.int
            ]
```

### How `using [...]` Matches Types

1. Each expression inside `using [ ... ]` is type-checked in the current scope.
2. When `derive` encounters a field or variant payload of type `T`, it checks the `using` list **first** (before built-in rules or recursive structural derivation).
3. If an entry in `using` has the matching derived type for `T` (for example `JC.Codec Status` when deriving `JC.Codec` / `JC.CodecOf`, or `Default.Default Align` when deriving `Default.Default`), that entry is used directly.
4. For polymorphic helper values (such as `Merge.custom (\_ b -> b)` or `Record.leaf`), give the helper a concrete type annotation so the compiler knows which type `T` it targets:

```elm
alignMerger : Merge.Merger Align
alignMerger =
    Merge.custom (\_ b -> b)

mergeStyle : CellStyle -> CellStyle -> CellStyle
mergeStyle =
    Merge.merge (derive Merge.Merger CellStyle using [ alignMerger ])
```

5. Multiple overrides can be listed in any order — they are matched by type, not by position.

---

## 5. How Derivation Works & Inspecting Plain Elm (`elm expand`)

Generic derivation happens **completely at compile time** during type checking and elaboration:

1. Every `#field` expands to `{ name = "field", get = \r -> r.field, set = \v r -> { r | field = v } }`.
2. Every `derive ...` expands to ordinary Elm function calls using the bundled standard library.
3. Every `Tea.MsgOf Model` expands to a normal generated `type` union.
4. Every backend (Truffle interpreter, bytecode VM, JavaScript, WebAssembly, TypeScript) receives **100% plain standard Elm AST** with zero runtime reflection overhead.

You can inspect the exact plain Elm code generated for any module with `elm expand`:

```bash
elm expand --ext=generics src/UserCodec.elm
```

This is useful for learning how a derivation works, debugging subtle type errors, or exporting plain Elm 0.19.1 code.

---

## 6. Design Guardrails (Staying True to Elm)

To keep codebases readable and prevent fragmented dialects:

- **No user-defined `protocol` declarations.** Generic derivations live in the bundled standard library — just like Elm's built-in `number`, `comparable`, and `appendable`.
- **No global `instance` declarations except `Tea.Component`.** All customization for codecs, defaults, mergers, walkers, forms, DB rows, and fuzzers is explicit and local via `using [ ... ]` or fluent builders (`toBuilder` / `build`).
- **No leaked compiler hooks.** Internal derivation functions are hidden from every library's public `exposing` list, so documentation and editor completions stay clean and small.
- **Standard libraries stay stock Elm.** `Db` and `Fuzz` remain 100% standard Elm 0.19.1; their generic companions live in `Db.Generic` and `Fuzz.Generic` and are only auto-resolved when `generics` is enabled.

> **For compiler contributors:** Adding a brand-new generic library to `elm-lang` still requires zero Java changes — just add a bundled `.elm` module under `src/main/elm/lib/` and register it in `BundledLibs.GENERIC_KNOWN`.
