# HTML Form Editors (`Form.Editor`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`Form.Editor` derives a complete, interactive HTML form / inspector directly from any record type. Every control emits the **updated record** (`r -> msg`), so your `update` function only needs a single message constructor (like `SetSettings Settings`) instead of one `Msg` per form input.

---

## 1. Quick Start

```elm
import Form.Editor as FE
import Html exposing (Html)


type alias Settings =
    { title : String
    , freqX : Int
    , phase : Float
    , stroke : String
    , animate : Bool
    , notes : String
    , internalId : Int
    }


settingsEditor : FE.EditorOf Settings
settingsEditor =
    derive FE.EditorOf Settings
        |> FE.toBuilder
        |> FE.label #title "Chart Title"
        |> FE.placeholder #title "Untitled"
        |> FE.label #freqX "X Frequency"
        |> FE.intRange #freqX 1 12 1
        |> FE.label #phase "Phase (rad)"
        |> FE.range #phase 0 6.28 0.01
        |> FE.label #stroke "Stroke Colour"
        |> FE.color #stroke
        |> FE.label #animate "Animate"
        |> FE.label #notes "Notes"
        |> FE.textarea #notes 4
        |> FE.hide #internalId
        |> FE.build


type Msg
    = SetSettings Settings


view : Settings -> Html Msg
view settings =
    FE.view settingsEditor SetSettings settings
```

---

## 2. Default Widgets & Generated CSS Classes

Out of the box, `derive FE.EditorOf MyRecord` picks a sensible HTML control for every field type:

| Elm field type | Default widget | HTML control & CSS classes |
| --- | --- | --- |
| `String` | `FE.stringWidget` | `<div class="form-field"><label class="form-label">...</label><input type="text" class="form-input"></div>` |
| `Int` | `FE.intWidget` | `<input type="number" class="form-input">` (keeps previous value on partial/invalid input) |
| `Float` | `FE.floatWidget` | `<input type="number" step="any" class="form-input">` |
| `Bool` | `FE.boolWidget` | `<div class="form-field form-check"><label><input type="checkbox" class="form-checkbox"> ...</label></div>` |
| `Maybe String` | `FE.maybeStringWidget` | Text input where blank string maps to `Nothing` and non-empty maps to `Just s` |

Override individual fields with specialized built-in controls:
- `FE.range` / `FE.intRange` → `<div class="form-field form-range">` with `.form-range-head`, `.form-label`, `.form-value`, and `<input type="range">`
- `FE.color` → `<div class="form-field form-color">` with `<input type="color">`
- `FE.textarea` → `<textarea class="form-textarea" rows="N">`
- `FE.select` → `<select class="form-select">` with `<option>` elements

---

## 3. Complete `Form.Editor` API

### Building & Rendering

| Function | Signature | Purpose |
| --- | --- | --- |
| `FE.toBuilder` | `EditorOf r -> BuilderOf r` | Open a derived editor for field customization |
| `FE.build` | `BuilderOf r -> EditorOf r` | Finalize the editor |
| `FE.view` | `EditorOf r -> (r -> msg) -> r -> Html msg` | Render `<div class="form-editor">...</div>`, emitting `toMsg updatedRecord` on every change |

### Field Modifiers (All Compile-Time Checked via `#field`)

| Modifier | Signature | Purpose |
| --- | --- | --- |
| `FE.label` | `Field ... -> String -> Builder -> Builder` | Human-readable label (defaults to the Elm field name) |
| `FE.placeholder` | `Field ... -> String -> Builder -> Builder` | Input placeholder hint |
| `FE.range` | `Field ... Float -> Float -> Float -> Float -> Builder -> Builder` | Float range slider (`min`, `max`, `step`) with live numeric readout |
| `FE.intRange` | `Field ... Int -> Int -> Int -> Int -> Builder -> Builder` | Integer range slider (`min`, `max`, `step`) with live readout |
| `FE.color` | `Field ... String -> Builder -> Builder` | Native `<input type="color">` swatch |
| `FE.textarea` | `Field ... String -> Int -> Builder -> Builder` | Multi-line `<textarea>` with `rows` height |
| `FE.select` | `Field ... String -> List ( String, String ) -> Builder -> Builder` | Dropdown of `( value, label )` choices |
| `FE.hide` | `Field ... a -> Builder -> Builder` | Hide a field from the rendered form (great for splitting one record across tabs/sections or hiding internal IDs) |
| `FE.withWidget` | `Field ... a -> Widget a -> Builder -> Builder` | Replace a field's renderer with any custom `FE.Widget a` |
| `FE.customWidget` | `(String -> String -> a -> (a -> msg) -> Html msg) -> Widget a` | Build a reusable custom widget receiving `label`, `placeholder`, `currentValue`, and `onChange` |

---

## 4. Worked Examples

### Example 1: Splitting One Record into Basic & Folded "Advanced" Sections

Keep a single flat `Form` record as your source of truth, and derive two editors from it — each hiding the other group's fields:

```elm
import Form.Editor as FE
import Html exposing (Html, div, node, text)
import Html.Attributes exposing (class)


type alias ChartForm =
    { mark : String
    , csv : String
    , xField : String
    , yField : String
    , title : String
    , opacity : Float
    , tooltip : Bool
    }


basicEditor : List String -> FE.EditorOf ChartForm
basicEditor columns =
    let
        colOptions =
            List.map (\c -> ( c, c )) columns
    in
    derive FE.EditorOf ChartForm
        |> FE.toBuilder
        |> FE.label #mark "Chart type"
        |> FE.select #mark [ ( "bar", "Bar" ), ( "line", "Line" ), ( "point", "Scatter" ) ]
        |> FE.label #csv "Data (CSV)"
        |> FE.textarea #csv 8
        |> FE.label #xField "X axis"
        |> FE.select #xField colOptions
        |> FE.label #yField "Y axis"
        |> FE.select #yField colOptions
        |> FE.hide #title
        |> FE.hide #opacity
        |> FE.hide #tooltip
        |> FE.build


advancedEditor : FE.EditorOf ChartForm
advancedEditor =
    derive FE.EditorOf ChartForm
        |> FE.toBuilder
        |> FE.hide #mark
        |> FE.hide #csv
        |> FE.hide #xField
        |> FE.hide #yField
        |> FE.label #title "Chart title"
        |> FE.placeholder #title "My chart"
        |> FE.label #opacity "Opacity"
        |> FE.range #opacity 0 1 0.05
        |> FE.label #tooltip "Show tooltip"
        |> FE.build


viewPanel : List String -> (ChartForm -> msg) -> ChartForm -> Html msg
viewPanel cols onUpdate form =
    div [ class "panel" ]
        [ FE.view (basicEditor cols) onUpdate form
        , node "details"
            []
            [ node "summary" [] [ text "Advanced" ]
            , FE.view advancedEditor onUpdate form
            ]
        ]
```

### Example 2: Custom Blur-on-Change Widget Preserving Bespoke App CSS

If your app uses its own design-system CSS classes or wants text inputs to emit on `"change"` (blur) rather than every keystroke, wrap your markup in `FE.customWidget`:

```elm
import Form.Editor as FE
import Html exposing (div, input, text)
import Html.Attributes exposing (class, placeholder, value)
import Html.Events exposing (on)
import Json.Decode as D


blurTextWidget : FE.Widget String
blurTextWidget =
    FE.customWidget
        (\lbl hint current onChange ->
            div [ class "wiz-field" ]
                [ div [ class "wiz-field-label" ] [ text lbl ]
                , input
                    [ class "wiz-input"
                    , placeholder hint
                    , value current
                    , on "change" (D.map onChange (D.at [ "target", "value" ] D.string))
                    ]
                    []
                ]
        )
```

Attach it to any `String` field via `|> FE.withWidget #title blurTextWidget`, or apply it to **every** `String` field in a form by passing `using [ blurTextWidget ]` directly to `derive FE.EditorOf MyForm`!

### Example 3: Custom Enum Picker Widget via `using [...]`

Combine `Enum` and `FE.customWidget` so custom enum fields in a record render as `<select>` dropdowns automatically:

```elm
import Enum
import Form.Editor as FE
import Html exposing (div, label, option, select, text)
import Html.Attributes exposing (class, selected, value)
import Html.Events exposing (onInput)


enumWidget : Enum.Enum a -> FE.Widget a
enumWidget enum =
    FE.customWidget
        (\lbl _ current onChange ->
            div [ class "form-field" ]
                [ label [ class "form-label" ] [ text lbl ]
                , select
                    [ class "form-select"
                    , onInput (\s -> Enum.fromString enum s |> Maybe.withDefault current |> onChange)
                    ]
                    (List.map
                        (\item ->
                            let
                                name =
                                    Enum.toString enum item
                            in
                            option [ value name, selected (item == current) ] [ text name ]
                        )
                        (Enum.all enum)
                    )
                ]
        )


-- Use directly inside any derived form:
editor : FE.EditorOf MyModel
editor =
    derive FE.EditorOf MyModel using [ enumWidget alignmentEnum ]
```

---

## See Also

- [Fields & Variants](ext-fields.md) — `#field` lenses used to target form fields.
- [Enums, Tables & Tag Names](ext-enums.md) — pair with `FE.customWidget` for exhaustive dropdowns.
- [TEA Component Routing](ext-tea.md) — embed a form editor panel inside a multi-panel TEA app.
