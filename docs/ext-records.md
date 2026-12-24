# Homogeneous Records (`Record`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

Sometimes a record has many named fields that all share the **exact same value type** — for example, a color `Palette` (all `String`s), four-sided `Borders` (all `Maybe Border`), a translation table (all `String`s), or a row of numeric metrics (all `Float`s).

`Record.Table` lets you list keys and values, map, fold, and patch such records by name — while **catching mixed-type records at compile time**.

---

## 1. Complete `Record` API

| Function / Type | Signature | Behavior |
| --- | --- | --- |
| `Record.Table r v` | Opaque type | Generated table for a record `r` whose fields all have type `v` |
| `Record.Leaf v` | Opaque type | Marker telling `derive` to treat a custom type `v` as a single field value |
| `Record.leaf` | `Leaf v` | Create a leaf marker for a custom type (pass via `using [...]`) |
| `Record.keys` | `Table r v -> List String` | All field names of `r` in declaration order |
| `Record.values` | `Table r v -> r -> List v` | All field values of `r` in declaration order |
| `Record.toPairs` | `Table r v -> r -> List ( String, v )` | All `( fieldName, value )` pairs in declaration order |
| `Record.mapValues` | `Table r v -> (v -> v) -> r -> r` | Apply a function to every field value |
| `Record.mapWithKey` | `Table r v -> (String -> v -> v) -> r -> r` | Transform every field value with access to its field name |
| `Record.fromDict` | `Table r v -> Dict String v -> r -> r` | Update fields of a base record from a `Dict String v` (missing keys keep base values) |
| `Record.foldl` | `Table r v -> (String -> v -> acc -> acc) -> acc -> r -> acc` | Fold over every `( fieldName, value )` pair left to right |

---

## 2. Built-In Leaf Types & Compile-Time Safety

Built-in field value types supported automatically:
- `Int`, `Float`, `String`, `Bool`, `Char`
- `Maybe a` (when `a` is a leaf type)
- `List a` (when `a` is a leaf type)

For any custom type `MyType` (or `Maybe MyType` / `List MyType`), declare a typed `Record.Leaf` value and pass it via `using [...]`:

```elm
borderLeaf : Record.Leaf Border
borderLeaf =
    Record.leaf

bordersTable : Record.Table Borders (Maybe Border)
bordersTable =
    derive Record.Table Borders using [ borderLeaf ]
```

### Static Safety on Mixed Records

If a record mixes field types (for example `{ name : String, age : Int }`), `derive Record.Table Mixed` fails to compile immediately with a type mismatch (`String` vs `Int`). You can never accidentally turn a heterogeneous record into a `Record.Table`.

---

## 3. Worked Examples

### Example 1: Generating CSS Custom Properties from a Color Palette

```elm
import Record


type alias Palette =
    { primary : String
    , secondary : String
    , success : String
    , info : String
    , warning : String
    , danger : String
    , light : String
    , dark : String
    }


paletteTable : Record.Table Palette String
paletteTable =
    derive Record.Table Palette


-- Convert every palette color to CSS variables in declaration order:
cssVariables : Palette -> List ( String, String )
cssVariables palette =
    Record.toPairs paletteTable palette
        |> List.map (\( name, hex ) -> ( "--bs-" ++ name, hex ))


-- Generate button rules for every variant except light/dark:
buttonColors : Palette -> List ( String, String )
buttonColors palette =
    Record.toPairs paletteTable palette
        |> List.filter (\( name, _ ) -> name /= "light" && name /= "dark")


-- Normalize every hex string in the palette at once:
normalizePalette : Palette -> Palette
normalizePalette =
    Record.mapValues paletteTable (String.trim >> String.toLower)
```

### Example 2: 4-Edge CSS Borders with Custom Leaf Type (`Maybe Border`)

```elm
import Record


type BorderStyle
    = Thin
    | Medium
    | Thick
    | Dashed


type alias Border =
    { style : BorderStyle
    , color : String
    }


type alias Borders =
    { top : Maybe Border
    , right : Maybe Border
    , bottom : Maybe Border
    , left : Maybe Border
    }


borderLeaf : Record.Leaf Border
borderLeaf =
    Record.leaf


bordersTable : Record.Table Borders (Maybe Border)
bordersTable =
    derive Record.Table Borders using [ borderLeaf ]


borderInlineCss : (Border -> String) -> Borders -> List ( String, String )
borderInlineCss toCss borders =
    Record.toPairs bordersTable borders
        |> List.filterMap
            (\( side, maybeBorder ) ->
                Maybe.map (\b -> ( "border-" ++ side, toCss b )) maybeBorder
            )
```

### Example 3: Translating / Patching an I18n Record with `Record.fromDict`

Keep full compile-time safety for every UI string while still letting users or translators override any subset of keys from a `Dict String String`:

```elm
import Dict exposing (Dict)
import Record


type alias Labels =
    { save : String
    , cancel : String
    , delete : String
    , searchPlaceholder : String
    }


labelsTable : Record.Table Labels String
labelsTable =
    derive Record.Table Labels


english : Labels
english =
    { save = "Save"
    , cancel = "Cancel"
    , delete = "Delete"
    , searchPlaceholder = "Search..."
    }


-- Apply partial overrides (e.g. loaded from JSON or a .properties file):
applyOverrides : Dict String String -> Labels
applyOverrides overrides =
    Record.fromDict labelsTable overrides english


-- Audit which keys exist in the translation schema:
allTranslationKeys : List String
allTranslationKeys =
    Record.keys labelsTable
```

### Example 4: Computing Summaries Over Numeric Metric Records with `Record.foldl`

```elm
import Record


type alias Metrics =
    { cpu : Float
    , memory : Float
    , disk : Float
    , network : Float
    }


metricsTable : Record.Table Metrics Float
metricsTable =
    derive Record.Table Metrics


hottestMetric : Metrics -> ( String, Float )
hottestMetric m =
    Record.foldl metricsTable
        (\name val ( bestName, bestVal ) ->
            if val > bestVal then
                ( name, val )

            else
                ( bestName, bestVal )
        )
        ( "none", -1.0 )
        m
```

---

## See Also

- [Fields & Variants](ext-fields.md) — `derive Field.Table` for **heterogeneous** records (different field types).
- [Key=Value Configs](ext-kv.md) — parse and format `key=value` config records with mixed types.
- [Merging & Averaging](ext-merge.md) — merge or average records field by field.
