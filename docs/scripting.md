# Shell scripting in Elm

`elm script <file.elm> [args…]` runs an Elm file as a command-line script on the JVM interpreter — inspired by [elm-posix](https://github.com/albertdahlin/elm-posix). Your script defines a `main : Posix.Io` value that describes what I/O steps to run. The runner executes those steps in order and exits with your script's exit code.

## The Posix module

Build your `Io` workflow with these helpers. Steps that return a value take a callback function so you can decide what to run next:

| Helper | Type | Effect |
|---|---|---|
| `print` | `String -> Io -> Io` | Write a line to stdout, then continue. |
| `readLine` | `(String -> Io) -> Io` | Read a line from stdin (empty at EOF). |
| `readFile` | `String -> (Result String String -> Io) -> Io` | Read a whole file. |
| `writeFile` | `String -> String -> Io -> Io` | Write a string to a file. |
| `getArgs` | `(List String -> Io) -> Io` | The process arguments. |
| `getEnv` | `String -> (Maybe String -> Io) -> Io` | An environment variable. |
| `listDir` | `String -> (Result String (List String) -> Io) -> Io` | A directory's entries. |
| `exit` | `Int -> Io` | Exit with a status code. |
| `done` | `Io` | Finish successfully (exit 0). |

## Hello, args

```elm
module Main exposing (main)

import Posix exposing (..)

main : Io
main =
    getArgs (\args -> print ("hello " ++ String.join " " args) done)
```

```sh
elm script hello.elm world      # prints: hello world
```

## A worked example: word count

The bundled [`WordCount.elm`](../src/main/elm/scripts/WordCount.elm) is a `wc`-style
counter — it reads each file argument, counts lines/words/characters, prints a line per file and a
total, and handles missing files with a non-zero exit:

```sh
elm script WordCount README.md docs/scripting.md
```

The name `WordCount` resolves to the bundled demo; you can also pass any path to your own script.

## Structured shell commands (the Bash module)

The bundled [`Bash`](../src/main/elm/lib/Bash.elm) module provides common shell commands that return **typed Elm values** instead of raw text you have to parse by hand. For example, `ls` and `find` return `Entry` records, `grep` returns `Match` records, `wc` returns a `Counts` record, and `exec` returns a `Proc` record:

| Command | Result | Like |
|---|---|---|
| `ls` / `find` | `List Entry` `{ name, path, isDir, size, modified }` | `ls` / `find` |
| `grep` | `List Match` `{ lineNumber, line }` | `grep` |
| `wc` | `Counts` `{ lines, words, chars }` | `wc` |
| `head` / `tail` / `sort` / `uniq` | `List String` | the same |
| `stat` | `Entry` | `stat` |
| `du` | `Int` (bytes) | `du -s` |
| `touch` / `mkdir` / `rm` / `cp` / `mv` | `String` (the path) | the same |
| `pwd` / `which` / `env` | path / `Maybe path` / `List (String, String)` | the same |
| `exec` | `Proc` `{ exitCode, stdout, stderr }` | run a process |

Because the results are typed, you process them with ordinary list/record code. For example, list a
directory and total the size of its files:

```elm
module Main exposing (main)

import Bash exposing (..)

main : Io
main =
    ls "." (\result ->
        case result of
            Ok entries ->
                let
                    files = List.filter (\e -> not e.isDir) entries
                    total = List.foldl (\e acc -> acc + e.size) 0 files
                in
                print (String.fromInt (List.length files) ++ " files, " ++ String.fromInt total ++ " bytes") done

            Err message ->
                print ("error: " ++ message) (exit 1)
    )
```

The bundled [`FolderReport.elm`](../src/main/elm/scripts/FolderReport.elm) goes further —
it `find`s a directory recursively and prints a report from the structured entries:

```sh
elm script FolderReport src/main/elm/lib
```

```text
Folder report for src/main/elm/lib
----------------------------------------
Files:        7
Directories:  1
Total size:   28 KB

Largest files:
  Posix.elm (6 KB)
  Bash.elm (5 KB)
  Server.elm (3 KB)
  Site.elm (3 KB)
  Test.elm (2 KB)

By extension:
  .elm: 7
```

And `exec` runs an external process, handing back its exit code and captured output:

```elm
exec "git" [ "rev-parse", "--short", "HEAD" ] (\result ->
    case result of
        Ok proc -> print ("HEAD is " ++ String.trim proc.stdout) done
        Err message -> print message (exit 1)
)
```

```text
HEAD is 7a6146c
```

## Text-processing libraries (Awk, M4, Csv)

These bundled libraries help Elm scripts work with classic Unix tools and CSV files. `Awk` and `M4` generate source text for `awk` and `m4` as plain `String` values that you can save to a file or pass to `Bash.exec`. `Csv` parses and encodes CSV data directly in Elm. Because all three are pure functions (no `Io`), they are easy to combine and unit-test.

### Awk

[`Awk`](../src/main/elm/lib/Awk.elm) **builds `awk` program text** — it does not run `awk` itself. An `awk` program is a list of `pattern { action }` rules (`begin`, `end`, `on cond`, `matchLine re`, `eachLine`). Use `program` to render the script, `oneLiner` to single-quote it for a shell command, and `invocation` to build the argument list for `Bash.exec "awk"`. Expression helpers generate `awk` syntax: `field 1` becomes `$1`, `nf`/`nr` refer to field/record counts, `print`/`printf`/`assign`/`addTo` build statements, `call` invokes functions (`substr`, `toupper`, `gsub`, …), and `matches` builds `~ /re/`.

```elm
import Awk exposing (..)
import Bash

-- awk 'BEGIN { FS="," } { s += $2 } END { print s }' data.csv
sumCommand : List String
sumCommand =
    invocation
        [ begin [ assign "FS" (str ",") ]
        , eachLine [ addTo "s" (field 2) ]
        , end [ print [ var "s" ] ]
        ]
        [ "data.csv" ]

run : Bash.Io
run =
    Bash.exec "awk" sumCommand (\_ -> Bash.done)
```

The bundled `AwkSum.elm` demo prints the awk command to sum a column:
`elm script AwkSum.elm 2 sales.csv`.

### M4

[`M4`](../src/main/elm/lib/M4.elm) **builds `m4` macro text** to save as a `.m4` file or pipe into `m4` — it does not run `m4` itself. Use `define` and `undefine` for macro definitions, `call` to invoke a macro, and `program` to join statements into a full file. Inside a macro body, `arg 1` becomes `$1`, `args` is `$*`, `argCount` is `$#`, and `macroName` is `$0`. Helpers like `ifelse`, `ifdef`, `eval`, `include`, `quote`, and `dnl` emit the corresponding `m4` builtins.

```elm
import M4

-- define(`greet', `Hello $1!')dnl
-- greet(`world')
out : String
out =
    M4.program
        [ M4.define "greet" ("Hello " ++ M4.arg 1 ++ "!") ++ M4.dnl
        , M4.call "greet" [ M4.quote "world" ]
        ]
```

The bundled `M4Expand.elm` demo emits such a program: `elm script M4Expand.elm world` (pipe it to
`m4` to get `Hello world!`).

### Csv

[`Csv`](../src/main/elm/lib/Csv.elm) parses and encodes RFC-4180 CSV: `parse` returns rows
of fields (honouring quoted fields with embedded commas/newlines), `encode` is the inverse, and
`parseWithHeader` pairs each row with the header columns (records, looked up with `get`).

```elm
import Csv

-- [["a","b,c"],["1","2"]]
rows : List (List String)
rows =
    Csv.parse "a,\"b,c\"\n1,2"
```

`CsvReport.elm` renders a CSV as an HTML table page (`Csv` + `Site`):
`elm script CsvReport.elm people.csv > report.html`.

## How it runs

Because a script's `Io` value is plain data, you can test it without touching real files or terminals by walking the `Io` steps with fake input and output. In production, `ScriptRunner` runs each step against real streams and files, passes each result to your callback, and returns the exit code from `exit` or `done`.
