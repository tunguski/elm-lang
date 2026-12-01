# Record Defaults (`Default`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`Default` synthesizes the standard empty/zero default value for any record — including deeply nested records — so you never have to hand-maintain 15-field `emptyStyle`, `emptyDraft`, or `zeroMetrics` literals every time a field is added.

---

## 1. Complete `Default` API

| Function / Type | Signature | Purpose |
| --- | --- | --- |
| `Default.Default a` | Opaque type | Derived default recipe for type `a` |
| `Default.value` | `Default a -> a` | Extract the default value |
| `Default.custom` | `a -> Default a` | Supply a custom default value for a type (used in `using [ ... ]`) |

---

## 2. Built-In Default Values

Every standard Elm primitive and container has a built-in default:

| Elm type | Default value |
| --- | --- |
| `Int` | `0` |
| `Float` | `0.0` |
| `String` | `""` |
| `Bool` | `False` |
| `Char` | `' '` |
| `()` | `()` |
| `Maybe a` | `Nothing` |
| `List a` | `[]` |
| `Array a` | `Array.empty` |
| `Set a` | `Set.empty` |
| `Dict k v` | `Dict.empty` |
| `( a, b )` | `( defaultA, defaultB )` |
| `( a, b, c )` | `( defaultA, defaultB, defaultC )` |
| Nested records | Derived field-by-field recursively |

---

## 3. Worked Examples

### Example 1: Zero / Empty UI State Records

```elm
import Default


type alias TableState =
    { sortCol : Maybe String
    , desc : Bool
    , filter : String
    , expanded : Bool
    }


defaultTable : TableState
defaultTable =
    Default.value (derive Default.Default TableState)

-- Result: { sortCol = Nothing, desc = False, filter = "", expanded = False }
```

### Example 2: Mostly-Zero Record with Partial Overrides

When 9 out of 11 fields start at `0.0` and only 2 have non-zero baselines, derive the zero record and override just those 2 fields:

```elm
import Default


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


emptySnapshot : Snapshot
emptySnapshot =
    let
        zero =
            Default.value (derive Default.Default Snapshot)
    in
    { zero | wellbeing = 1.0, trustLevel = 0.5 }
```

### Example 3: Custom Types Inside Records via `using [...]`

If a record contains a custom type (such as `Align` or `BorderStyle`), supply its default locally with `using [ Default.custom ... ]`:

```elm
import Default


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


emptyStyle : CellStyle
emptyStyle =
    Default.value (derive Default.Default CellStyle using [ Default.custom AlignLeft ])
```

Notice that `align` is `Maybe Align`, so its resulting default value is `Nothing` — passing `Default.custom AlignLeft` satisfies the inner `Align` requirement cleanly without registering any global instance.

### Example 4: Nested Records & Equipment Templates

```elm
import Default


type alias EquipBonus =
    { damage : Int
    , defense : Int
    , maxHp : Int
    , plus : Int
    , cursed : Bool
    , enchant : String
    }


emptyBonus : EquipBonus
emptyBonus =
    Default.value (derive Default.Default EquipBonus)


-- Define dozens of items without repeating all 6 zero fields:
ironSword : EquipBonus
ironSword =
    { emptyBonus | damage = 6 }


cursedRing : EquipBonus
cursedRing =
    { emptyBonus | maxHp = 15, cursed = True }
```

---

## See Also

- [Merging & Averaging](ext-merge.md) — pair `Default.value` with `Merge.mergeAll` to fold a list of partial overlays onto an empty base.
- [Key=Value Configs](ext-kv.md) — use `Default.value` as defaults for `Kv.Codec.optional`.
