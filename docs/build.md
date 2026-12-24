# The build tool (`elm build`)

`elm build [phase]` runs a build **written in Elm**. It follows Maven's model — a declarative project and a fixed list of phases — but custom build steps are ordinary Elm functions instead of plugins. One file can describe an entire **multi-module** build.

> Status: the lifecycle, declarative project model, planner, and core tasks are ready to use; richer dependency resolution and additional built-in tasks can be added over time.

## How it works

A build file exposes `project : Build.Project` (in any module — `Main` by convention), built with the
bundled `Build` library:

```elm
module Main exposing (project)

import Build exposing (..)


project : Project
project =
    Build.project "my-app" "1.0.0"
        [ module_ "app" "." |> withEntry "src/Main.elm" |> withOutput "out" ]
```

Run it:

```text
elm build              # validate → compile → test → package (the default)
elm build test         # everything up to the test phase
elm build install      # the whole lifecycle
elm build clean        # remove every module's output
elm build --dry-run    # print the plan (phases, goals, tasks) without running it
elm build --watch      # re-run whenever a .elm file changes (Ctrl-C to stop)
elm build --init       # scaffold a starter build.elm
elm build install -f packages.build.elm   # a non-default build file
```

The runner loads `project`, builds the execution plan, and runs each step:

1. **Plan** — `Build.plan <phase> project` turns the project into an ordered list of steps (`phase` → `module` → `goal` → `tasks`). Because planning is pure Elm, you can inspect or unit-test the plan without touching disk.
2. **Execute** — tasks run in order and stop at the first failure, returning that task's exit code.

Relative paths resolve against the **build file's directory** (just like Maven uses the directory containing `pom.xml`), so the build works the same no matter which directory you run it from.

## The lifecycle

The phases are fixed and ordered. Asking for a phase runs **every earlier phase first**:

| Phase | Intent |
|---|---|
| `validate` | Check the project is sound (e.g. type-check). |
| `compile` | Produce the compiled artifacts. |
| `test` | Run the test suites. |
| `package` | Assemble the distributable output. |
| `verify` | Run checks on the packaged result. |
| `install` | Make it available locally. |

`clean` is **not** part of this chain — it is a separate operation you request explicitly, exactly
as in Maven.

## Modules and goals

A `Module` is one buildable unit (Maven calls them modules; a `Project` lists several):

| Field | Meaning |
|---|---|
| `name` | The module's name (used in artifact names and log lines). |
| `path` | Its root directory. |
| `entry` | Its main source file (default `<path>/src/Main.elm`). |
| `sources` | Extra source files/globs. |
| `dependencies` | `List Dependency` (name + version). |
| `output` | Its target directory (default `<path>/build`). |
| `goals` | The goals bound to phases (empty → the defaults apply). |

Build a module with `module_ name path` and refine it with `withEntry`, `withSources`,
`withDependencies`, `withOutput`, `withGoals`, `addGoal`.

A **goal** is the work bound to a phase. It is just a function `Module -> List Task`:

```elm
goal : Phase -> String -> (Module -> List Task) -> Goal
```

When a module declares no goals, the **default lifecycle bindings** (`defaultGoals`) apply: validate
type-checks the entry, compile makes the output dir and emits a JS bundle, test runs the module's
`tests/` directory, package zips the output to `dist/<name>.zip`, and install copies that archive
into `build-repo/`. To keep the defaults *and* add your own, include them explicitly:

```elm
module_ "app" "."
    |> withGoals
        (defaultGoals
            ++ [ goal Package "bundle" (\m -> [ copy (m.output ++ "/app.js") "dist/app.js" ]) ]
        )
```

Declaring any goals **replaces** the defaults, so you stay in full control.

## Tasks

A goal produces a list of `Task`s — the atomic actions the runner performs. Use the lowercase
builders:

| Builder | Action |
|---|---|
| `check : String -> Task` | Type-check an entry file (fails the build on a type error). |
| `compile : Backend -> String -> String -> Task` | Compile an entry file to a target (`JS`, `Wasm`, `WasmGc`). |
| `test : String -> Task` | Run the tests under a directory (a no-op if absent). |
| `archive : String -> String -> Task` | Zip a directory tree into an archive file. |
| `exec : String -> List String -> Task` | Run an external command (the escape hatch). |
| `makeDir : String -> Task` | Create a directory. |
| `copy : String -> String -> Task` | Copy a file or directory tree. |
| `remove : String -> Task` | Delete a path (recursively). |
| `writeFile : String -> String -> Task` | Write a file. |
| `markdown : String -> String -> Task` | Render a Markdown file to an HTML fragment file. |
| `script : String -> List String -> Task` | Run an Elm script (`main : Posix.Io`, with the Posix/Bash/Site libraries in scope) — relative path arguments resolve against the build dir. |
| `log : String -> Task` | Print a line. |

Because a goal is plain Elm, you can compute its tasks however you like — branch on the module name,
map over `m.sources`, generate files, shell out. That is the whole "custom function" story: no
plugin packaging, just functions.

Together, these tasks are enough to build a complete **static site** from `build.elm`: `compile JS` emits live demo pages, `markdown` converts guides to HTML fragments, and `script` runs a layout script built with the [Site library](site.md).

## A multi-module build

One file, several modules, one shared lifecycle:

```elm
module Main exposing (project)

import Build exposing (..)


project : Project
project =
    Build.project "suite" "2.1.0"
        [ module_ "core" "core" |> withOutput "core/out"
        , module_ "web" "web"
            |> withEntry "web/src/Main.elm"
            |> withDependencies [ dependency "suite/core" "2.1.0" ]
            |> withGoals
                (defaultGoals
                    ++ [ goal Package "wasm" (\m -> [ compile WasmGc m.entry (m.output ++ "/web.wasm") ]) ]
                )
        ]
```

`elm build package` runs `validate`, then `compile`, then `test`, then `package` — each phase across
**every** module (Maven reactor order) — so the whole suite is built from this single definition.

## Using it in your project

1. Add `build.elm` exposing `project : Build.Project`.
2. `import Build exposing (..)` — the library is bundled, nothing to install.
3. List your modules; lean on `defaultGoals`, then add `goal`s for anything project-specific.
4. Run `elm build` (or a specific phase); use `elm build clean` to start fresh.
