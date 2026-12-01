# Fields & Variants (`#field`, `Field`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

In standard Elm, `.age` gives you a getter function (`{ r | age : a } -> a`), but there is no built-in way to pass a **field updater** or **field name** as a first-class value. The `#field` syntax and the `Field` module fill that gap — and serve as the typed foundation for [JSON Builders](ext-json.md), [HTML Forms](ext-forms.md), [Key=Value Configs](ext-kv.md), and [TEA Routing](ext-tea.md).

---

## 1. The `#field` Literal

Prefix any lowercase field name with `#` to construct a row-polymorphic `Field`:

```elm
import Field exposing (Field)

-- `#age` has type:
--   Field { r | age : a } a
--
-- It desugars at compile time to:
--   { name = "age"
--   , get = \r -> r.age
--   , set = \v r -> { r | age = v }
--   }
```

### Core Types

```elm
type alias Field record value =
    { name : String
    , get : record -> value
    , set : value -> record -> record
    }

type alias Setter record value =
    value -> record -> record
```

Because `#field` is row-polymorphic, `#name` works on **any** record that has a `name` field — and fails to compile if you mistype the field name or pass the wrong value type.

---

## 2. Complete `Field` API

### Record Field Helpers

| Function | Signature | What it does |
| --- | --- | --- |
| `Field.modify` | `Field r a -> (a -> a) -> r -> r` | Read a field, apply a function, and write the new value back |
| `Field.compose` | `Field a b -> Field b c -> Field a c` | Chain two fields to reach into nested records (`name` joins with `"."`) |
| `Field.mapGet` | `(a -> a) -> Field r a -> Field r a` | Post-process values returned by `.get` |
| `Field.mapSet` | `(a -> a) -> Field r a -> Field r a` | Pre-process values passed to `.set` (e.g. `String.trim`, `clamp`) |
| `derive Field.Table R` | `Fields Field R` | Generate a typed record holding a `Field R T` for every field of `R` |

### Custom-Type Variant Helpers (`Field.Variant`)

`Field.Variant` is the custom-type counterpart to `Field`: it targets **one specific branch** of a custom type so you can read, check, or update its payload without repeating `case` expressions.

```elm
type alias Variant custom value =
    { preview : custom -> Maybe value
    , review : value -> custom
    }
```

| Function | Signature | What it does |
| --- | --- | --- |
| `Field.preview` | `Variant s a -> s -> Maybe a` | Extract the payload if the value matches this variant |
| `Field.review` | `Variant s a -> a -> s` | Construct the custom type from a payload |
| `Field.isVariant` | `Variant s a -> s -> Bool` | Check whether a value is this variant |
| `Field.modifyVariant` | `Variant s a -> (a -> a) -> s -> s` | Transform the payload if it matches; leave other variants untouched |
| `Field.setVariant` | `Variant s a -> a -> s -> s` | Replace the payload if it matches; leave other variants untouched |
| `Field.composeVariant` | `Variant s a -> Variant a b -> Variant s b` | Compose two nested variants |
| `Field.variantField` | `Variant s a -> Field a b -> { preview, modify, set }` | Target a specific record field inside a custom-type variant |

---

## 3. Worked Examples

### Example 1: Reusable Field Updaters & Toggles

Instead of writing a separate toggle/setter for every boolean or optional flag on a large record (such as a spreadsheet `CellStyle`), write one helper and pass `#field`:

```elm
import Field exposing (Field)


type alias CellStyle =
    { bold : Bool
    , italic : Bool
    , underline : Bool
    , strikethrough : Bool
    , color : Maybe String
    , background : Maybe String
    }


toggleFlag : Field CellStyle Bool -> CellStyle -> CellStyle
toggleFlag field =
    Field.modify field not


setOpt : Field CellStyle (Maybe a) -> a -> CellStyle -> CellStyle
setOpt field val =
    field.set (Just val)


toggleBold : CellStyle -> CellStyle
toggleBold =
    toggleFlag #bold


toggleItalic : CellStyle -> CellStyle
toggleItalic =
    toggleFlag #italic


withColor : String -> CellStyle -> CellStyle
withColor =
    setOpt #color
```

### Example 2: Deep Nested Record Updates with `Field.compose`

Standard Elm nested record updates require awkward `let` bindings. `Field.compose` chains `#field` lenses cleanly:

```elm
import Field exposing (Field)


type alias Config =
    { server : { host : String, port_ : Int }
    , ui : { theme : { accent : String, dark : Bool } }
    }


accentField : Field Config String
accentField =
    Field.compose #ui (Field.compose #theme #accent)


portField : Field Config Int
portField =
    Field.compose #server #port_


-- accentField.name == "ui.theme.accent"
-- accentField.get cfg == "#5fabdc"

rethemed : Config -> Config
rethemed cfg =
    cfg
        |> accentField.set "#e11d48"
        |> Field.modify portField (\p -> p + 1)
```

### Example 3: Validating / Normalizing Setters with `Field.mapSet`

Attach normalization rules directly to a field lens once, then reuse that lens across your UI and update logic:

```elm
import Field exposing (Field)


type alias Profile =
    { username : String
    , volume : Int
    }


cleanUsername : Field Profile String
cleanUsername =
    Field.mapSet (String.trim >> String.toLower) #username


clampedVolume : Field Profile Int
clampedVolume =
    Field.mapSet (clamp 0 100) #volume


-- clampedVolume.set 250 profile  -->  { profile | volume = 100 }
-- cleanUsername.set "  Ada  " profile  -->  { profile | username = "ada" }
```

### Example 4: Typed Field Tables (`derive Field.Table`)

`derive Field.Table User` generates a record with the **exact same field names** as `User`, where every field holds its typed `Field User FieldType`:

```elm
import Field exposing (Field)


type alias User =
    { id : Int
    , name : String
    , active : Bool
    }


userFields : Fields Field User
userFields =
    derive Field.Table User


-- userFields.id     : Field User Int
-- userFields.name   : Field User String
-- userFields.active : Field User Bool

updated : User -> User
updated user =
    user
        |> userFields.name.set "Grace"
        |> Field.modify userFields.active not
```

Trying to write `userFields.id.set "not-an-int"` or `userFields.nonexistent` is caught at compile time.

### Example 5: Updating Data Inside Custom Types with `Field.Variant` & `Field.variantField`

In games, editors, and ASTs, records are often nested inside a custom type. `Field.Variant` + `Field.variantField` eliminates repeated pattern-match-and-reconstruct code:

```elm
import Field exposing (Variant)


type alias EquipBonus =
    { damage : Int
    , plus : Int
    , cursed : Bool
    , enchant : String
    }


type alias WandSpec =
    { charges : Int
    , maxCharges : Int
    }


type ItemKind
    = Consumable String
    | Equipment EquipBonus
    | Wand WandSpec
    | Key


equipmentVariant : Variant ItemKind EquipBonus
equipmentVariant =
    { preview =
        \kind ->
            case kind of
                Equipment bonus ->
                    Just bonus

                _ ->
                    Nothing
    , review = Equipment
    }


wandVariant : Variant ItemKind WandSpec
wandVariant =
    { preview =
        \kind ->
            case kind of
                Wand spec ->
                    Just spec

                _ ->
                    Nothing
    , review = Wand
    }


-- Target individual fields inside the Equipment variant:
equipEnchant =
    Field.variantField equipmentVariant #enchant


equipCursed =
    Field.variantField equipmentVariant #cursed


-- Clean, one-line item transformations (non-matching items pass through unchanged):
setEnchant : String -> ItemKind -> ItemKind
setEnchant name =
    equipEnchant.set name


uncurse : ItemKind -> ItemKind
uncurse =
    equipCursed.set False


upgradeGear : ItemKind -> ItemKind
upgradeGear =
    Field.modifyVariant equipmentVariant (\b -> { b | plus = b.plus + 1, cursed = False })


rechargeWand : ItemKind -> ItemKind
rechargeWand =
    Field.modifyVariant wandVariant (\w -> { w | charges = w.maxCharges })
```

---

## See Also

- [JSON Codecs & Builders](ext-json.md) — uses `#field` to rename, default, omit, and customize JSON fields.
- [HTML Form Editors](ext-forms.md) — uses `#field` to attach labels, sliders, and widgets to form fields.
- [TEA Component Routing](ext-tea.md) — uses `#field` to select child component slots in `Tea.view`, `Tea.after`, `Tea.withOut`, and `Tea.withContext`.
- [Homogeneous Records](ext-records.md) — iterate over all fields of a same-typed record at once.
