# Enums, Tables & Tag Names (`Enum`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

The `Enum` module covers three related everyday patterns:
1. **`Enum.Enum a`** — list, stringify, parse, index, and cycle through **nullary** custom types (custom types whose constructors carry no arguments).
2. **`Enum.Table a v`** — total, `O(1)` `Array`-backed lookup tables keyed by an `Enum` (replacing multiple parallel `case` functions).
3. **`Enum.TagName a`** — extract constructor names and declaration indices from **any** custom type, even variants carrying arbitrary payloads, functions, or `Html`.

---

## 1. `Enum.Enum` (Nullary Custom Types)

```elm
import Enum


type Difficulty
    = Easy
    | Medium
    | Hard
    | Hardcore


difficultyEnum : Enum.Enum Difficulty
difficultyEnum =
    derive Enum.Enum Difficulty
```

If you attempt to derive `Enum.Enum` on a custom type that has a payload-carrying constructor (like `Custom Int`), the compiler rejects it with a clear compile-time error — use `Enum.TagName` for payload-carrying unions instead.

### Complete `Enum.Enum` API

| Function | Signature | Behavior |
| --- | --- | --- |
| `Enum.all` | `Enum a -> List a` | Every constructor in declaration order |
| `Enum.size` | `Enum a -> Int` | Total number of constructors (`O(1)`) |
| `Enum.index` | `Enum a -> a -> Int` | Zero-based declaration index (`O(1)`) |
| `Enum.fromIndex` | `Enum a -> Int -> Maybe a` | Look up constructor by zero-based index (`O(1)`) |
| `Enum.toString` | `Enum a -> a -> String` | Exact Elm constructor name (e.g. `"Hardcore"`) |
| `Enum.fromString` | `Enum a -> String -> Maybe a` | Exact case-sensitive parse (`"Hardcore"` → `Just Hardcore`) |
| `Enum.fromStringLower` | `Enum a -> String -> Maybe a` | Case-insensitive parse (`"hardcore"` / `"HARDCORE"` → `Just Hardcore`) |
| `Enum.fromBy` | `Enum a -> (a -> String) -> String -> Maybe a` | Invert any custom formatting function over `Enum.all` |
| `Enum.next` | `Enum a -> a -> a` | Next constructor in declaration order, wrapping last → first |

---

## 2. `Enum.Table` (`O(1)` Total Lookup Tables)

In games, editors, and UI themes, you often end up with 4–6 separate `case` expressions over the same enum (`unitSpeed`, `maxHp`, `attackDamage`, `attackRange`, `attackCooldown`, `unitPower`). `Enum.Table` stores a single precomputed `Array` indexed by `Enum.index`, guaranteeing every constructor has an entry and every lookup is `O(1)`.

### Complete `Enum.Table` API

| Function | Signature | Behavior |
| --- | --- | --- |
| `Enum.table` | `Enum a -> (a -> v) -> Table a v` | Build a dense table by evaluating `fn` once per constructor |
| `Enum.get` | `Table a v -> a -> v` | Total `O(1)` lookup (never returns `Maybe`) |
| `Enum.set` | `a -> v -> Table a v -> Table a v` | Return a new table with one constructor's value updated (`O(1)`) |
| `Enum.mapTable` | `(v -> w) -> Table a v -> Table a w` | Transform every stored value |
| `Enum.toList` | `Table a v -> List ( a, v )` | All `( constructor, value )` pairs in declaration order |

---

## 3. `Enum.TagName` (Any Custom Type, With or Without Payloads)

Unlike `Enum.Enum`, `Enum.TagName` **ignores all constructor payloads** (up to 8 arguments per variant, including functions, records, or `Html`). It works on every custom type in Elm.

### Complete `Enum.TagName` API

| Function | Signature | Behavior |
| --- | --- | --- |
| `Enum.tagName` | `TagName a -> a -> String` | Exact Elm constructor name of any value |
| `Enum.tagIndex` | `TagName a -> a -> Int` | Zero-based declaration index of any value |

---

## 4. Worked Examples

### Example 1: Dropdown Picker, CLI Flag & JSON Codec from One `Enum`

```elm
import Enum
import Html exposing (Html, option, select, text)
import Html.Attributes exposing (selected, value)
import Html.Events exposing (onInput)
import Json.Codec as JC
import Json.Decode as D
import Json.Encode as E


type ChartKind
    = Bar
    | Line
    | Scatter
    | Histogram
    | MultiLine
    | Pie


chartKindEnum : Enum.Enum ChartKind
chartKindEnum =
    derive Enum.Enum ChartKind


label : ChartKind -> String
label kind =
    case kind of
        MultiLine ->
            "Lines"

        _ ->
            Enum.toString chartKindEnum kind


-- Parse back from a custom label using `Enum.fromBy`:
fromLabel : String -> Maybe ChartKind
fromLabel =
    Enum.fromBy chartKindEnum label


-- Render a complete <select> guaranteed never to miss a variant:
picker : ChartKind -> (ChartKind -> msg) -> Html msg
picker current onPick =
    select
        [ onInput (\s -> Enum.fromStringLower chartKindEnum s |> Maybe.withDefault current |> onPick) ]
        (List.map
            (\k ->
                option
                    [ value (String.toLower (Enum.toString chartKindEnum k))
                    , selected (k == current)
                    ]
                    [ text (label k) ]
            )
            (Enum.all chartKindEnum)
        )


-- Compact lowercase string JSON codec:
chartKindCodec : JC.Codec ChartKind
chartKindCodec =
    JC.custom
        (Enum.toString chartKindEnum >> String.toLower >> E.string)
        (D.string
            |> D.andThen
                (\s ->
                    case Enum.fromStringLower chartKindEnum s of
                        Just k ->
                            D.succeed k

                        Nothing ->
                            D.fail ("Unknown chart kind: " ++ s)
                )
        )
```

### Example 2: Cyclic Toolbar Toggle with `Enum.next`

```elm
import Enum


type ColorMode
    = Fixed
    | Cycle
    | Gradient
    | Pulse


modeEnum : Enum.Enum ColorMode
modeEnum =
    derive Enum.Enum ColorMode


nextMode : String -> String
nextMode modeStr =
    Enum.fromStringLower modeEnum modeStr
        |> Maybe.map (Enum.next modeEnum >> Enum.toString modeEnum >> String.toLower)
        |> Maybe.withDefault "fixed"
```

### Example 3: Consolidating Game Unit Stats into an `O(1)` `Enum.Table`

Instead of six parallel `case` functions evaluated every game tick, define one specs table:

```elm
import Enum


type UnitKind
    = Worker
    | Soldier
    | Archer
    | Knight


type alias UnitStats =
    { speed : Float
    , maxHp : Int
    , damage : Int
    , range : Float
    , cooldown : Int
    , power : Int
    }


unitKindEnum : Enum.Enum UnitKind
unitKindEnum =
    derive Enum.Enum UnitKind


unitStatsTable : Enum.Table UnitKind UnitStats
unitStatsTable =
    Enum.table unitKindEnum
        (\kind ->
            case kind of
                Worker ->
                    { speed = 0.18, maxHp = 30, damage = 3, range = 1.2, cooldown = 6, power = 25 }

                Soldier ->
                    { speed = 0.19, maxHp = 60, damage = 9, range = 1.4, cooldown = 4, power = 55 }

                Archer ->
                    { speed = 0.2, maxHp = 42, damage = 8, range = 4.2, cooldown = 4, power = 65 }

                Knight ->
                    { speed = 0.27, maxHp = 115, damage = 16, range = 1.5, cooldown = 5, power = 110 }
        )


maxHp : UnitKind -> Int
maxHp kind =
    (Enum.get unitStatsTable kind).maxHp


-- Apply a global damage buff to all units at once:
buffedStats : Enum.Table UnitKind UnitStats
buffedStats =
    Enum.mapTable (\s -> { s | damage = s.damage + 2 }) unitStatsTable
```

### Example 4: Labels & Logging for Payload-Carrying Unions with `Enum.TagName`

When a union has 14 variants carrying records or `Html`, `Enum.TagName` gives you every constructor name in 2 lines — even when a variant holds `Html Never` or a function!

```elm
import Enum
import Html exposing (Html)


type Layout
    = Cover { title : String, subtitle : String }
    | Section { title : String }
    | Statement { headline : String }
    | Bullets { title : String, items : List String }
    | TwoCol { title : String, left : List String, right : List String }
    | Quote { quote : String, author : String }
    | Metrics { title : String, stats : List ( String, String ) }
    | Steps { title : String, steps : List String }
    | Compare { title : String, options : List String }
    | Diagram { title : String, render : () -> Html Never }
    | Custom (Html Never)


layoutTag : Enum.TagName Layout
layoutTag =
    derive Enum.TagName Layout


-- Override only the 4 labels that differ from the Elm constructor name:
layoutKind : Layout -> String
layoutKind layout =
    case layout of
        Bullets _ ->
            "Points"

        TwoCol _ ->
            "Two columns"

        Steps _ ->
            "Process"

        Compare _ ->
            "Options"

        _ ->
            Enum.tagName layoutTag layout


-- Compare constructor identity without matching payloads:
sameLayoutKind : Layout -> Layout -> Bool
sameLayoutKind a b =
    Enum.tagIndex layoutTag a == Enum.tagIndex layoutTag b
```

---

## See Also

- [Generic Test Fuzzers](ext-fuzz.md) — fuzz-test every variant of your `Enum` and verify `Enum.Table` invariants automatically.
- [JSON Codecs & Builders](ext-json.md) — `UnionConfig` for serializing custom types directly.
