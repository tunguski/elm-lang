# Merging & Averaging (`Merge`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`Merge` provides two derived record operations that show up constantly in styling, configuration layering, analytics, and simulations:

1. **`Merge.Merger a`** — combine two records field by field (and fold lists of records with `Merge.mergeAll`).
2. **`Merge.Average a`** — compute the field-by-field arithmetic mean across a `List` of numeric records.

---

## 1. Complete `Merge` API

| Function / Type | Signature | Purpose |
| --- | --- | --- |
| `Merge.Merger a` | Opaque type | Derived or custom two-value merge strategy |
| `Merge.merge` | `Merger a -> a -> a -> a` | Merge `base` and `top` (`merge merger base top`) |
| `Merge.mergeAll` | `Merger a -> a -> List a -> a` | Fold a list of overlays onto an initial base value |
| `Merge.custom` | `(a -> a -> a) -> Merger a` | Custom merge rule for a specific type (pass via `using [...]`) |
| `Merge.Average a` | Opaque type | Derived or custom numeric list-averaging strategy |
| `Merge.average` | `Average a -> List a -> a` | Average a list of numeric records field by field |
| `Merge.customAverage` | `(List a -> a) -> Average a` | Custom averaging rule for a specific type (pass via `using [...]`) |

---

## 2. Built-In Field Rules

### `Merge.Merger` Rules (`merge base top`)

| Field type | Rule | Intuition |
| --- | --- | --- |
| `Int` | `base + top` | Sums counters and bonuses |
| `Float` | `base + top` | Sums weights and deltas |
| `String` | `base ++ top` | Concatenates strings |
| `Bool` | `base \|\| top` | Any `True` flag stays enabled (bold, italic, etc.) |
| `Maybe a` | `Just x` on `top` overrides `base`; `Nothing` keeps `base` | Right-biased optional override (CSS/config layering) |
| `List a` | `base ++ top` | Appends class lists or tags |
| `Set comparable` | `Set.union base top` | Combines sets |
| `Dict comparable v` | `Dict.union top base` | Right-biased key override |
| `( a, b )` / `( a, b, c )` | Element-by-element merge | Recursively merges tuple elements |
| Nested records | Field-by-field merge | Recursively merges nested records |

### `Merge.Average` Rules (`average items`)

| Field type | Rule on non-empty list | Rule on `[]` |
| --- | --- | --- |
| `Float` | `List.sum xs / toFloat (List.length xs)` | `0.0` |
| `Int` | `round (toFloat (List.sum xs) / toFloat (List.length xs))` | `0` |
| `( a, b )` / `( a, b, c )` | Element-by-element average | Zero tuple |
| Nested numeric records | Field-by-field average | Zero record |

---

## 3. Worked Examples

### Example 1: Layering Spreadsheet / UI Styles (`Merge.Merger` + `Default`)

Combine a cell's static style with any number of matching conditional-formatting rules:

```elm
import Default
import Merge


type Align
    = AlignLeft
    | AlignCenter
    | AlignRight


type alias CellStyle =
    { classes : List String
    , bold : Bool
    , italic : Bool
    , underline : Bool
    , strikethrough : Bool
    , align : Maybe Align
    , color : Maybe String
    , background : Maybe String
    , fontFamily : Maybe String
    , fontSize : Maybe Int
    }


alignMerger : Merge.Merger Align
alignMerger =
    Merge.custom (\_ b -> b)


styleMerger : Merge.Merger CellStyle
styleMerger =
    derive Merge.Merger CellStyle using [ alignMerger ]


emptyStyle : CellStyle
emptyStyle =
    Default.value (derive Default.Default CellStyle using [ Default.custom AlignLeft ])


mergeStyle : CellStyle -> CellStyle -> CellStyle
mergeStyle =
    Merge.merge styleMerger


effectiveStyle : CellStyle -> List CellStyle -> CellStyle
effectiveStyle base conditionalRules =
    Merge.mergeAll styleMerger base conditionalRules
```

When merging `{ emptyStyle | classes = [ "num" ], bold = True, color = Just "#000" }` with `{ emptyStyle | classes = [ "warn" ], italic = True, color = Just "#c00" }`:
- `classes` becomes `[ "num", "warn" ]`
- `bold` is `True`, `italic` is `True`
- `color` becomes `Just "#c00"` (right-biased override)

### Example 2: Overriding a Built-In Field Rule with `using [...]`

Want `Int` fields to take the **maximum** instead of summing? Pass a `Merge.Merger Int` in `using [...]`:

```elm
import Merge


type alias Permissions =
    { canRead : Bool
    , canWrite : Bool
    , rateLimitTier : Int
    , scopes : List String
    }


maxInt : Merge.Merger Int
maxInt =
    Merge.custom max


mergePermissions : Permissions -> Permissions -> Permissions
mergePermissions =
    Merge.merge (derive Merge.Merger Permissions using [ maxInt ])
```

### Example 3: Averaging Multi-Field Simulation Snapshots (`Merge.Average`)

Instead of manually writing `sum .cooperation`, `sum .coercion`, `sum .wellbeing`, ... across 11 fields, derive `Merge.Average` once:

```elm
import Merge


type alias Snapshot =
    { time : Float
    , cooperation : Float
    , coercion : Float
    , asking : Float
    , wellbeing : Float
    , misperception : Float
    , baseline : Float
    , warmthBias : Float
    , trustLevel : Float
    , inequality : Float
    , isolation : Float
    }


snapshotAverage : Merge.Average Snapshot
snapshotAverage =
    derive Merge.Average Snapshot


summarizeRun : Float -> List Snapshot -> Snapshot
summarizeRun totalTicks tailWindow =
    let
        avg =
            Merge.average snapshotAverage tailWindow
    in
    { avg | time = totalTicks }


averageAcrossReplicates : List Snapshot -> Snapshot
averageAcrossReplicates runs =
    Merge.average snapshotAverage runs
```

If you add a 12th metric field to `Snapshot`, both `summarizeRun` and `averageAcrossReplicates` automatically include it with zero edits.

---

## See Also

- [Record Defaults](ext-defaults.md) — pair `Default.value` with `Merge.mergeAll`.
- [Generic Test Fuzzers](ext-fuzz.md) — test that your `mergeStyle` works consistently with `emptyStyle` and repeated merges across 100 generated inputs.
