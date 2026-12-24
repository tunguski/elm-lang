# Backends

One shared front end (lexer, parser, and type checker) feeds **six** backends: five that run Elm code, and one that generates a TypeScript/JavaScript project for another web framework. All execution backends share the same runtime semantics and are checked against each other by [cross-backend differential tests](../src/test/java/pl/matsuo/elm/DifferentialPropertyTest.java).

This guide explains what each backend does, how to run it, and when to choose it. For a full list of supported Elm features, see [Language Coverage](language-coverage.md).

## At a glance

| Backend | Invoke | Language fragment | Effects | Best for |
|---|---|---|---|---|
| **Truffle interpreter** | `run` / `eval` / `repl` / `script` / `server` / `test` (default) | the full language | headless (real `Http`/`Random`/files via Java) | development, scripting, tests — the reference semantics |
| **Bytecode VM** | `run --backend bytecode`, `eval --backend bytecode` | the full language | headless | a compact, allocation-light alternative interpreter |
| **JavaScript** | `make` / `js` (`-o out.js` / HTML) | the full language | the browser: virtual-DOM, Random/Http/Time/Task/File, WebGL | shipping apps to the web |
| **WASM (linear memory)** | `wasm` (`-o out.wasm`) | a broad runtime subset (below) | none (pure compute) | portable numeric/list/record/string compute |
| **WasmGC** | `bench`, differential tests (library code path `WasmGc`) | a broad subset on GC refs | none | GC-managed structured compute without manual memory |
| **TypeScript** | `ts` (`-o dir` `--framework react|mithril|angular`) | the full language | the framework, plus Http/Json/Task/Time/Random/Navigation | emitting a maintainable front-end project, not a bundle |

The five executing backends are exercised together by `elm bench` (fib, list-fold, record-update) and the differential
property suite.

The TypeScript backend is the odd one out: it does not run Elm, it emits a project for npm and Vite
to build. See **[the TypeScript backend](ts-backend.md)** for how its one compiler covers three
frameworks.

## Truffle interpreter (the reference)

The compiler turns Elm code into Truffle AST nodes backed by indexed `VirtualFrame` slots, inline call caches, and native loop nodes. On GraalVM, hot functions and tail-recursive loops compile directly to native machine code. This is the default backend and the reference implementation: every other backend is tested against it. It runs the full language and supports real HTTP, file, and timer I/O in `elm run`, `elm script`, and `elm server` (while `elm test` runs deterministically offline).

## Bytecode VM

Compiles Elm to a compact, portable bytecode format (`.elmbc`) that runs on a pure-Java stack VM with no GraalVM dependency. It supports tail-call optimization (`TAIL_CALL`), local variable slots, inline caches, and specialized opcodes. It supports the same language and semantics as the Truffle interpreter and is useful wherever you want a small, portable JVM runtime.

## JavaScript

Generates readable JavaScript paired with a small browser runtime (`kernel.js` and `dom.js`). It bundles multi-module projects and provides a full browser runtime: virtual-DOM diffing for The Elm Architecture (`Browser.sandbox`, `element`, `document`, `application`), plus `Random`, `Http`, `Time`, `Task`, `File`, `Browser.Dom`, `Browser.Events`, and WebGL. Use `elm make --optimize` to remove unused code and minify the output for production.

## WASM — linear memory

Emits a `.wasm` binary directly (with no external assembler) for pure computation:

- `Int`, `Bool`, and `Float` values,
- a growable linear-memory heap for **lists**, **tuples**, **custom types**, **strings**, and **records**,
- **first-class functions**, closures, and currying,
- **tail calls** via WebAssembly `return_call`, so deep tail recursion runs in constant stack space,
- `case` matching over lists, tuples, custom types, and `Int`/`Char` literals,
- list concatenation (`++`) and partially applied constructors.

Because it performs no browser or OS effects, linear-memory WASM is well suited for pure computation inside any WebAssembly host.

## WasmGC

A second WebAssembly backend targeting host **garbage-collected** `struct` and `array` references — no linear memory or manual memory management needed. It supports `Int`, `Bool`, `Float`, `String`, lists, tuples, closed records, custom types (including recursive and polymorphic types such as `Maybe` and `Result`), pattern matching, list `(++)`, destructuring parameters, capturing closures, and currying via `call_ref`.

## Choosing a backend

- **Day-to-day development, scripts, servers, and tests** → Truffle interpreter (default). Full language, real I/O, and the best diagnostics.
- **Shipping a web app** → JavaScript backend (`elm make`).
- **Integrating with React, Mithril, or Angular** → [TypeScript backend](ts-backend.md) (`elm ts`).
- **Portable pure compute** (sandboxes, plugins, edge runtimes) → linear-memory WASM, or WasmGC when your host supports WebAssembly GC types.
- **Portable JVM execution without GraalVM** → Bytecode VM (`--backend bytecode`).
