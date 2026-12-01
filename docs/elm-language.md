# Elm Language & Toolchain Guide

`elm-lang` is a complete, from-scratch implementation of **standard Elm 0.19.1** written in Java on GraalVM. Out of the box, with no flags enabled, it compiles and runs standard Elm code across five execution backends (Truffle JIT interpreter, bytecode VM, JavaScript, WebAssembly, and TypeScript) and includes a full developer toolchain.

> Looking for the opt-in language extensions (`#field`, `derive`, `Tea.Router`, generic JSON, tree walking, and more)? See the [Extensions Overview](extensions.md).

---

## 1. Core Elm Syntax at a Glance

Elm is a small, statically typed, pure functional language with Hindley-Milner type inference, immutable data, and no runtime `null` or `undefined` exceptions.

### Values, Functions, and Pipes

```elm
module Main exposing (main)

import Html exposing (Html, text)


greeting : String -> String
greeting name =
    "Hello, " ++ String.trim name ++ "!"


-- Currying and partial application
add : Int -> Int -> Int
add a b =
    a + b


addTen : Int -> Int
addTen =
    add 10


-- Pipelines read top-to-bottom
normalizeScores : List Int -> List Int
normalizeScores scores =
    scores
        |> List.filter (\n -> n >= 0)
        |> List.map (min 100)
        |> List.sort


main : Html msg
main =
    text (greeting "Elm")
```

### Records & Extensible Record Types

Records are lightweight, structurally typed key-value bundles. Updating a record returns a new record without mutating the original.

```elm
type alias User =
    { id : Int
    , name : String
    , active : Bool
    }


-- Record aliases automatically create a constructor function:
ada : User
ada =
    User 1 "Ada" True


-- Record update syntax:
deactivate : User -> User
deactivate user =
    { user | active = False }


-- Extensible (row-polymorphic) functions accept any record with a `name : String` field:
displayName : { r | name : String } -> String
displayName entity =
    String.toUpper entity.name


-- Field accessors (.name) are ordinary functions:
allNames : List User -> List String
allNames users =
    List.map .name users
```

### Custom Types & Exhaustive Pattern Matching

Custom types model domain states explicitly. The compiler checks every `case` expression for exhaustiveness so missing cases are caught at compile time.

```elm
type LoadState a
    = Idle
    | Loading
    | Loaded a
    | Failed String


statusMessage : LoadState (List String) -> String
statusMessage state =
    case state of
        Idle ->
            "Click refresh to load data."

        Loading ->
            "Loading..."

        Loaded [] ->
            "No items found."

        Loaded items ->
            "Loaded " ++ String.fromInt (List.length items) ++ " items."

        Failed err ->
            "Error: " ++ err
```

### `let ... in`, `if ... then ... else`, and Destructuring

```elm
describePoint : ( Float, Float ) -> String
describePoint ( x, y ) =
    let
        distance =
            sqrt (x * x + y * y)

        label =
            if distance < 1 then
                "near origin"

            else
                "far"
    in
    label ++ " (" ++ String.fromFloat distance ++ ")"
```

---

## 2. The Elm Architecture (TEA)

Interactive web apps in Elm follow a single unidirectional loop:

1. **Model** — the complete state of your application.
2. **Msg** — every event that can happen (clicks, input, HTTP responses, timers).
3. **update** — a pure function `Msg -> Model -> ( Model, Cmd Msg )`.
4. **view** — a pure function `Model -> Html Msg`.
5. **subscriptions** — external event streams `Model -> Sub Msg`.

```elm
module Counter exposing (main)

import Browser
import Html exposing (Html, button, div, span, text)
import Html.Events exposing (onClick)


type alias Model =
    { count : Int }


init : Model
init =
    { count = 0 }


type Msg
    = Increment
    | Decrement
    | Reset


update : Msg -> Model -> Model
update msg model =
    case msg of
        Increment ->
            { model | count = model.count + 1 }

        Decrement ->
            { model | count = model.count - 1 }

        Reset ->
            { model | count = 0 }


view : Model -> Html Msg
view model =
    div []
        [ button [ onClick Decrement ] [ text "-" ]
        , span [] [ text (" " ++ String.fromInt model.count ++ " ") ]
        , button [ onClick Increment ] [ text "+" ]
        , button [ onClick Reset ] [ text "Reset" ]
        ]


main : Program () Model Msg
main =
    Browser.sandbox
        { init = init
        , update = update
        , view = view
        }
```

### Choosing a `Browser` Program Entry Point

| Entry point | Effects (`Cmd`/`Sub`) | URL & Navigation | Best for |
| --- | --- | --- | --- |
| `Browser.sandbox` | No | No | Pure interactive widgets and calculators |
| `Browser.element` | Yes | No | Embedded apps with HTTP, Random, Time, Ports |
| `Browser.document` | Yes | No | Full-page apps controlling `<title>` and `<body>` |
| `Browser.application` | Yes | Yes | Single-page apps with client-side URL routing |

---

## 3. Standard Library Overview

`elm-lang` implements the Elm 0.19.1 core and browser libraries natively across its backends:

| Area | Modules |
| --- | --- |
| Core types & math | `Basics`, `Bitwise`, `Char`, `String`, `Tuple`, `Maybe`, `Result` |
| Collections | `List`, `Array`, `Dict`, `Set`, `Bytes`, `Bytes.Encode`, `Bytes.Decode` |
| JSON | `Json.Decode`, `Json.Encode` |
| Effects & browser | `Browser`, `Browser.Dom`, `Browser.Events`, `Browser.Navigation`, `Http`, `Task`, `Process`, `Random`, `Time`, `Url`, `Url.Parser`, `Url.Parser.Query` |
| Views & graphics | `Html`, `Html.Attributes`, `Html.Events`, `Svg`, `Svg.Attributes`, `WebGL`, `Math.Vector*`, `Math.Matrix4` |
| Bundled extras | `List.Extra`, `Maybe.Extra`, `Result.Extra`, `String.Extra`, `Dict.Extra`, `Set.Extra`, `Tuple.Extra`, `Json.Decode.Extra`, `Hex`, `Base64`, `Url.Builder` |
| Scripting, servers & tooling | `Posix`, `Bash`, `Awk`, `M4`, `Csv`, `Server`, `Db`, `Site`, `Build`, `Test`, `Expect`, `Fuzz` |

See [Language Coverage](language-coverage.md) for the exact feature matrix and [Bundled Libraries](libraries.md) for the full library reference.

---

## 4. Command-Line Toolchain Reference

Every command supports `--help`. You can run `elm` via `java -jar target/elm.jar <command>` or `./elm.sh <command>`.

### Everyday Development

```bash
# Start a new project (creates elm.json and src/)
elm init

# Type-check a single module or a full elm.json project
elm check src/Main.elm
elm check --project=.

# Compile to a deployable HTML page or minified JS bundle
elm make src/Main.elm -o index.html
elm make --project=. -o app.js --optimize

# Run a live dev server (auto-recompiles on save)
elm reactor --port 8000

# Run an expression or a full module directly in the Truffle interpreter
elm eval "List.sum (List.range 1 100)"
elm run src/Main.elm

# Interactive REPL
elm repl
```

### Testing, Formatting, Linting & Docs

```bash
# Run unit and fuzz tests (supports --filter and --watch)
elm test test/MainTest.elm
elm test --filter "Parser" test/MainTest.elm

# Run doctests embedded in module comments
elm doctest src/

# Measure test coverage
elm coverage test/MainTest.elm

# Format code in place or check formatting in CI
elm format src/ --write
elm format src/ --check

# Static lint checks
elm lint src/

# Generate HTML API documentation
elm docs src/ -o docs-out/
```

### Packages & Projects

```bash
elm install elm/http
elm upgrade
elm uninstall elm/http
elm outdated
elm verify
elm diff
elm bump
elm vendor
```

### Backends, Scripting, Servers & Sites

| Command | Purpose | Guide |
| --- | --- | --- |
| `elm js` / `elm make` | Compile Elm to standalone JavaScript or HTML | [Backends](backends.md) |
| `elm wasm` | Compile Elm to WebAssembly (linear memory or WasmGC) | [Backends](backends.md) |
| `elm ts` | Compile Elm to TypeScript (React, Angular, Mithril scaffolds) | [TypeScript Backend](ts-backend.md) |
| `elm bytecode` | Compile and run on the compact bytecode VM | [Backends](backends.md) |
| `elm script` | Run Elm as a POSIX CLI script with file/process I/O | [Scripting](scripting.md) |
| `elm server` | Serve HTTP endpoints + JDBC SQL from pure Elm handlers | [Server](server.md) |
| `elm bundle` | Package a script or server into a standalone executable | [Scripting](scripting.md) |
| `elm build` | Declarative Elm-based build pipelines | [Build](build.md) |
| `elm gen-site` | Generate static HTML websites from pure Elm data | [Static Sites](site.md) |
| `elm lsp` | Language Server Protocol (hover, completion, diagnostics, rename) | [LSP](lsp.md) |
| `elm expand` | Expand `--ext=generics` code into plain standard Elm 0.19.1 | [Extensions](extensions.md) |

---

## 5. Quality-of-Life Supersets & Opt-In Extensions

Even without `--ext=generics`, this compiler supports a few harmless convenience supersets (like `type` / `type alias` inside `let`, qualified record-update bases such as `{ Chart.defaults | width = 800 }`, and `Char.isSpace`).

When you want **zero-boilerplate JSON codecs, typed `#field` lenses, automatic TEA component routing, enum lookup tables, record defaults/merging/averaging, recursive tree walking, SQL row decoders, HTML forms, or generic fuzzers**, opt in to the `generics` extension:

- Read the [Extensions Overview](extensions.md) to get started in 2 minutes.
- Browse any extension guide in the **Extensions** section of the sidebar for full options and examples.
