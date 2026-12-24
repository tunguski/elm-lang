# Examples

This page lists the interactive examples and standalone apps included with `elm-lang`. Every example from [elm-lang.org/examples](https://elm-lang.org/examples) (plus Conway's Game of Life) compiles to JavaScript and runs live in the browser. Beyond those examples, the project also includes larger web apps, CLI scripts, and HTTP server demos.

Status: ✅ = working and tested across the JVM and browser backends.

| # | Category | Title | Slug | Status | Features Exercised |
|---|----------|-------|------|--------|--------------------|
| 1 | HTML | Hello | `Hello` | ✅ | Static `Html.text` |
| 2 | HTML | Groceries | `Groceries` | ✅ | Static HTML lists and elements |
| 3 | HTML | Shapes | `Shapes` | ✅ | Static SVG shapes |
| 4 | User Input | Buttons | `Buttons` | ✅ | `Browser.sandbox`, `onClick`, `update` |
| 5 | User Input | Text Fields | `TextFields` | ✅ | `Browser.sandbox`, `onInput`, `String` |
| 6 | User Input | Forms | `Forms` | ✅ | Multiple inputs, validation, inline styles |
| 7 | Random | Numbers | `Numbers` | ✅ | `Browser.element`, `Cmd`, `Random` |
| 8 | Random | Cards | `Cards` | ✅ | `Random`, custom types |
| 9 | Random | Positions | `Positions` | ✅ | `Random.map2`, SVG |
| 10 | HTTP | Book | `Book` | ✅ | `Browser.element`, `Http.get`, plain text |
| 11 | HTTP | Quotes | `Quotes` | ✅ | `Http`, `Json.Decode` |
| 12 | Time | Time | `Time` | ✅ | `Time`, subscriptions, `Task` |
| 13 | Time | Clock | `Clock` | ✅ | `Time`, SVG clock face, subscriptions |
| 14 | Files | Upload | `Upload` | ✅ | File picker and JSON decoder |
| 15 | Files | Drag and Drop | `DragAndDrop` | ✅ | `File.Select` and drag hover state |
| 16 | Files | Image Previews | `ImagePreviews` | ✅ | `File.toUrl`, `Task.sequence`, data URLs |
| 17 | WebGL | Triangle | `Triangle` | ✅ | WebGL shaders, mesh, `<canvas>` |
| 18 | WebGL | Cube | `Cube` | ✅ | WebGL 3D cube and `Mat4` transforms |
| 19 | WebGL | Crate | `Crate` | ✅ | WebGL texture loading (`Task.attempt`) |
| 20 | WebGL | Thwomp | `Thwomp` | ✅ | WebGL, two textures, viewport sizing |
| 21 | WebGL | First Person | `FirstPerson` | ✅ | WebGL, keyboard input, `toHtmlWith` |
| 22 | Playground | Picture | `Picture` | ✅ | `evancz/elm-playground` SVG picture |
| 23 | Playground | Animation | `Animation` | ✅ | `elm-playground` frame animation |
| 24 | Playground | Mouse | `Mouse` | ✅ | `elm-playground` mouse tracking |
| 25 | Playground | Keyboard | `Keyboard` | ✅ | `elm-playground` keyboard input |
| 26 | Playground | Turtle | `Turtle` | ✅ | `elm-playground` sprite movement |
| 27 | Playground | Mario | `Mario` | ✅ | `elm-playground` platformer physics |
| 28 | Playground | Game of Life | `Life` | ✅ | Interactive cellular automaton grid |

## Live Gallery

The [Gallery](index.html) shows all 28 examples compiled to JavaScript and running live in your browser, with each page displaying the live demo alongside its highlighted Elm source code.

## Larger Showcase Apps

The site also includes larger multi-module Elm apps that run entirely in the browser with no backend server required:

- **[TodoMVC](todomvc.html)** — the classic todo app built with The Elm Architecture.
- **[RTS Mini](rts.html)** — a real-time strategy mini game ([github.com/tunguski/elm-rts](https://github.com/tunguski/elm-rts)). Build structures, train workers, gather resources with pathfinding around obstacles, and explore the map to win.
- **[Elm-in-Elm Editor](editor.html)** — a multi-file Elm playground with syntax highlighting, live preview, and a time-travel debugger ([github.com/tunguski/elm-editor](https://github.com/tunguski/elm-editor)).
- **[JS vs WASM](backends.html)** and **[Playground](playground.html)** — live browser comparisons running the same Elm code compiled to both JavaScript and WebAssembly.

## Execution Backends

`elm-lang` runs Elm code on five backends (see [Backends](backends.md) and [TypeScript Backend](ts-backend.md)):

1. **Truffle JIT interpreter** — fast AST interpreter on GraalVM with native JIT compilation for hot code.
2. **Bytecode VM** — portable pure-Java stack VM that runs `.elmbc` files without GraalVM.
3. **JavaScript compiler** — emits standalone JavaScript or HTML pages for browsers and Node.js.
4. **WebAssembly compiler** — emits linear-memory `.wasm` or WasmGC binaries.
5. **TypeScript compiler** — emits typed TypeScript modules with React, Angular, and Mithril scaffolds.

## Command-Line & Server Demos

`elm-lang` also runs Elm outside the browser. These bundled demos show scripts and HTTP servers:

| Demo | Run with | What it does | Guide |
|------|----------|--------------|-------|
| `WordCount` | `elm script WordCount <files…>` | Counts lines, words, and characters like `wc`. | [scripting.md](scripting.md) |
| `FolderReport` | `elm script FolderReport <dir>` | Walks a folder and prints file counts, total size, largest files, and counts by extension. | [scripting.md](scripting.md) |
| `BigFiles` | `elm script BigFiles [threshold] [dir]` | Lists files longer than a line threshold (default 1000), largest first. | [scripting.md](scripting.md) |
| `AwkSum` | `elm script AwkSum <col> <file>` | Builds an `awk` command to sum a column using the `Awk` library. | [scripting.md](scripting.md) |
| `CsvReport` | `elm script CsvReport <file.csv>` | Parses a CSV file and turns it into an HTML table page. | [scripting.md](scripting.md) |
| `M4Expand` | `elm script M4Expand <name>` | Generates an `m4` macro file using the `M4` builder. | [scripting.md](scripting.md) |
| `SimpleServerShowcase` | `elm server SimpleServerShowcase` | Stateless HTTP server with path routing and query parameters. | [server.md](server.md) |
| `LiveDashboard` | `elm server LiveDashboard` | Stateful HTTP server with a live timer-driven time series and auto-updating SVG chart. | [server.md](server.md) |

Passing a bundled demo name (such as `WordCount` or `LiveDashboard`) loads the built-in script directly. You can also pass a path to any `.elm` file of your own.
