# TEA Component Routing (`Tea`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

In large Elm apps with multiple panels, tabs, or pages, parent modules accumulate boilerplate: wrapper `Msg` constructors, forwarding `case` branches, `Cmd.map`, `Sub.map`, and `Html.map`. The `Tea` module removes that wiring while keeping every component 100% pure, typed, and explicit.

---

## 1. The Two-Step Pattern

### Step 1: Register a Child Component Once

In the child module, declare a `Tea.Component` instance. This is the **only** place `instance` is used in application code.

```elm
module Counter exposing (Model, Msg, init, update, view)

import Html exposing (Html, button, div, text)
import Html.Events exposing (onClick)
import Tea


type alias Model =
    { count : Int }


type Msg
    = Inc
    | Dec


init : Model
init =
    { count = 0 }


update : Msg -> Model -> ( Model, Cmd Msg )
update msg model =
    case msg of
        Inc ->
            ( { model | count = model.count + 1 }, Cmd.none )

        Dec ->
            ( { model | count = model.count - 1 }, Cmd.none )


view : Model -> Html Msg
view model =
    div []
        [ button [ onClick Dec ] [ text "-" ]
        , text (" " ++ String.fromInt model.count ++ " ")
        , button [ onClick Inc ] [ text "+" ]
        ]


instance Tea.Component Model where
    type Msg = Msg
    update = update
    subscriptions = Tea.noSubs
```

If a child's `update` is pure (`Msg -> Model -> Model`), wrap it with `Tea.pure`:

```elm
instance Tea.Component Model where
    type Msg = Msg
    update = Tea.pure pureUpdate
    subscriptions = Tea.noSubs
```

### Step 2: Derive a Router in the Parent

In the parent, let `Tea.MsgOf Model` synthesize the child-routing message union automatically, and derive `Tea.Router Model`:

```elm
module Main exposing (main)

import Browser
import Counter
import Html exposing (Html, button, div, h2, text)
import Html.Events exposing (onClick)
import Tea


type alias Model =
    { left : Counter.Model
    , right : Counter.Model
    , title : String -- plain data fields are ignored automatically
    }


type Msg
    = ResetAll
    | Child (Tea.MsgOf Model)


router : Tea.RouterOf Model Msg (Tea.MsgOf Model)
router =
    derive Tea.Router Model
        |> Tea.mount Child


update : Msg -> Model -> ( Model, Cmd Msg )
update msg model =
    case msg of
        ResetAll ->
            ( { model | left = Counter.init, right = Counter.init }, Cmd.none )

        Child sub ->
            Tea.update router sub model


subscriptions : Model -> Sub Msg
subscriptions model =
    Tea.subscriptions router model


view : Model -> Html Msg
view model =
    div []
        [ h2 [] [ text model.title ]
        , Tea.view router #left Counter.view model
        , Tea.view router #right Counter.view model
        , button [ onClick ResetAll ] [ text "Reset both" ]
        ]
```

Notice that `left` and `right` have the **exact same type** (`Counter.Model`), yet the router routes each panel independently via `#left` and `#right`.

---

## 2. Two Router Modes: `Tea.Router` vs `Tea.ExplicitRouter`

| Mode | Parent `Msg` | Derive expression | Best for |
| --- | --- | --- | --- |
| **`Tea.Router`** (recommended default) | `Child (Tea.MsgOf Model)` | `derive Tea.Router Model \|> Tea.mount Child` | Least boilerplate; adding/renaming a child field automatically updates routing |
| **`Tea.ExplicitRouter`** | Explicit constructors (`LeftMsg Counter.Msg`, ...) | `derive Tea.ExplicitRouter ( Model, Msg )` | Keeping your own public `Msg` constructors (e.g. library APIs or existing codebases) |

### Explicit Router Matching Rules

When using `derive Tea.ExplicitRouter ( Model, Msg )`, the compiler matches each child field (or union-model variant) to a 1-arg constructor of `Msg`:
1. First by name (`left` matches `Left` or `LeftMsg`; variant `Editor` matches `Editor` or `EditorMsg`).
2. Otherwise, if exactly one `Msg` constructor carries that child's `Msg` type, it matches uniquely by type.

For non-child constructors on `Msg` (like `ResetAll`), `Tea.tryUpdate` returns `Nothing`, letting your parent `update` handle them cleanly:

```elm
type Msg
    = ResetAll
    | LeftMsg Counter.Msg
    | RightMsg Counter.Msg


router : Tea.ExplicitRouterOf Model Msg
router =
    derive Tea.ExplicitRouter ( Model, Msg )


update : Msg -> Model -> ( Model, Cmd Msg )
update msg model =
    case Tea.tryUpdate router msg model of
        Just next ->
            next

        Nothing ->
            case msg of
                ResetAll ->
                    ( { model | left = Counter.init, right = Counter.init }, Cmd.none )

                _ ->
                    ( model, Cmd.none )
```

Or use `Tea.updateWith router fallbackUpdate msg model` as a one-liner!

---

## 3. Complete `Tea` API Reference

### Component Types & Adapters

| Name | Type / Signature | Purpose |
| --- | --- | --- |
| `Tea.Component model msg` | `{ update : msg -> model -> ( model, Cmd msg ), subscriptions : model -> Sub msg }` | Standard TEA child component |
| `Tea.ComponentWithOut model msg outMsg` | `{ update : msg -> model -> ( model, Cmd msg, Maybe outMsg ), subscriptions : model -> Sub msg }` | Child that emits `Maybe outMsg` to its parent |
| `Tea.ComponentWithContext ctx model msg` | `{ update : ctx -> msg -> model -> ( model, Cmd msg ), subscriptions : ctx -> model -> Sub msg }` | Child that reads parent-provided context `ctx` |
| `Tea.pure` | `(msg -> model -> model) -> msg -> model -> ( model, Cmd msg )` | Lift a pure update function |
| `Tea.noSubs` | `model -> Sub msg` | Always returns `Sub.none` |
| `Tea.ignoreOut` | `(msg -> model -> ( model, Cmd msg, Maybe outMsg )) -> ...` | Adapt an `OutMsg` update for default `Tea.Component` registration |
| `Tea.dictComponent` | `Component child msg -> Component (Dict comparable child) ( comparable, msg )` | Built-in container combinator for `Dict k Child` |
| `Tea.maybeComponent` | `Component child msg -> Component (Maybe child) msg` | Built-in container combinator for `Maybe Child` |
| `Tea.listComponent` | `Component child msg -> Component (List child) ( Int, msg )` | Built-in container combinator for `List Child` |

### Running & Rendering Routers

| Function | Used with | What it does |
| --- | --- | --- |
| `Tea.mount` | `Router` | Attach parent wrapper constructor (e.g. `Tea.mount Child`) |
| `Tea.update` | `Router` | Dispatch a `Tea.MsgOf Model` message |
| `Tea.tryUpdate` | `ExplicitRouter` | Returns `Just ( model, Cmd msg )` if `msg` belongs to a child, else `Nothing` |
| `Tea.updateWith` | `ExplicitRouter` | Try child routing first, otherwise call parent fallback handler |
| `Tea.subscriptions` | `Router` | Batch all child subscriptions mapped to `parentMsg` |
| `Tea.explicitSubscriptions` | `ExplicitRouter` | Batch all child subscriptions for an explicit router |
| `Tea.view` | `Router` (record model) | Render a child field: `Tea.view router #left Counter.view model` |
| `Tea.viewUnion` | `Router` (union model) | Map a union variant's view: `Tea.viewUnion router #editor (Editor.view sub)` |
| `Tea.explicitView` | `ExplicitRouter` (record model) | Render a child field with an explicit router |
| `Tea.explicitViewUnion` | `ExplicitRouter` (union model) | Map a union variant's view with an explicit router |
| `Tea.initSlot` | `Router` | Map a child's initial `( child, Cmd childMsg )` into `( child, Cmd parentMsg )` |
| `Tea.dispatchSlot` | Inside `afterWith` | Programmatically send a message to another child slot and batch its `Cmd` |

### Router Builder Modifiers

Convert with `Tea.toBuilder` / `Tea.build` (or `Tea.toExplicitBuilder` / `Tea.buildExplicit` for `ExplicitRouter`):

| `Router` modifier | `ExplicitRouter` modifier | What it does |
| --- | --- | --- |
| `Tea.before #slot hook` | `Tea.beforeExplicit` | Run `(childMsg -> parent -> ( parent, Cmd parentMsg ))` **before** the child updates |
| `Tea.after #slot hook` | `Tea.afterExplicit` | Run `(childMsg -> parent -> ( parent, Cmd parentMsg ))` **after** the child updates |
| `Tea.afterWith #slot hook` | `Tea.afterWithExplicit` | Like `after`, but also passes `slots` so you can call `Tea.dispatchSlot slots #otherSlot msg model` |
| `Tea.withUpdate #slot upd` | `Tea.withUpdateExplicit` | Replace the child's `update` function for this slot |
| `Tea.withSubscriptions #slot subs` | `Tea.withSubscriptionsExplicit` | Replace the child's `subscriptions` function for this slot |
| `Tea.withOut #slot comp onOut` | `Tea.withOutExplicit` | Wire a `ComponentWithOut` and handle `Just outMsg` in the parent |
| `Tea.withContext #slot getCtx comp` | `Tea.withContextExplicit` | Wire a `ComponentWithContext`, passing `getCtx model` on every update & subscription |
| `Tea.override #slot fn` | `Tea.overrideExplicit` | Completely replace how this slot handles messages |

---

## 4. Worked Examples

### Example 1: Cross-Slot Coordination (`afterWith` + `dispatchSlot`)

When `left` increments, automatically notify `right` (or log to an audit panel):

```elm
router : Tea.RouterOf Model Msg (Tea.MsgOf Model)
router =
    derive Tea.Router Model
        |> Tea.mount Child
        |> Tea.toBuilder
        |> Tea.afterWith #left
            (\slots childMsg model ->
                case childMsg of
                    Counter.Inc ->
                        Tea.dispatchSlot slots #right Counter.Inc model

                    Counter.Dec ->
                        ( model, Cmd.none )
            )
        |> Tea.build
```

### Example 2: `OutMsg` Component (`Tea.ComponentWithOut` + `Tea.withOut`)

A modal picker or login form notifies the parent when the user finishes, without knowing the parent's `Msg` type:

```elm
-- In Picker.elm:
type OutMsg
    = Selected String
    | Cancelled


component : Tea.ComponentWithOut Model Msg OutMsg
component =
    { update = updateWithOut
    , subscriptions = Tea.noSubs
    }


instance Tea.Component Model where
    type Msg = Msg
    update = Tea.ignoreOut updateWithOut
    subscriptions = Tea.noSubs


-- In Parent.elm:
router : Tea.RouterOf Model Msg (Tea.MsgOf Model)
router =
    derive Tea.Router Model
        |> Tea.mount Child
        |> Tea.toBuilder
        |> Tea.withOut #picker Picker.component handlePickerOut
        |> Tea.build


handlePickerOut : Picker.OutMsg -> Model -> ( Model, Cmd Msg )
handlePickerOut out model =
    case out of
        Picker.Selected choice ->
            ( { model | chosen = Just choice, modalOpen = False }, Cmd.none )

        Picker.Cancelled ->
            ( { model | modalOpen = False }, Cmd.none )
```

### Example 3: Shared Read-Only Context (`Tea.ComponentWithContext` + `Tea.withContext`)

Pass parent-owned context (such as an API base URL, auth token, or current files) into a child without duplicating it inside the child's `Model`:

```elm
-- In Preview.elm:
type alias Context =
    { files : List ( String, String )
    , darkMode : Bool
    }


component : Tea.ComponentWithContext Context Model Msg
component =
    { update = updateWithContext
    , subscriptions = subsWithContext
    }


-- In Shell.elm:
router : Tea.RouterOf Model Msg (Tea.MsgOf Model)
router =
    derive Tea.Router Model
        |> Tea.mount Child
        |> Tea.toBuilder
        |> Tea.withContext #preview (\m -> { files = m.files, darkMode = m.darkMode }) Preview.component
        |> Tea.build
```

### Example 4: Dynamic Child Collections (`Dict`, `Maybe`, `List`)

Container fields whose element type has a `Tea.Component` instance are routed automatically! Plain containers like `List String` or `Maybe Int` are safely ignored.

```elm
type alias WorkspaceModel =
    { tabs : Dict String Counter.Model   -- child msg is ( String, Counter.Msg )
    , pinned : Maybe Counter.Model       -- child msg is Counter.Msg
    , widgets : List Counter.Model       -- child msg is ( Int, Counter.Msg )
    , tags : List String                 -- ignored (String is not a Tea.Component)
    }


viewTab : WorkspaceModel -> String -> Counter.Model -> Html Msg
viewTab model tabId counter =
    Tea.view router #tabs (\_ -> Html.map (\m -> ( tabId, m )) (Counter.view counter)) model
```

### Example 5: Multi-Page Union Model (`viewUnion` / `explicitViewUnion`)

When your top-level `Model` is a custom type (one variant per page), both `Tea.Router` and `Tea.ExplicitRouter` route only when the active variant matches (stale messages from a previous page are safely ignored):

```elm
type PageModel
    = HomePage Home.Model
    | EditorPage Editor.Model
    | SettingsPage Settings.Model


type Msg
    = Navigate String
    | PageMsg (Tea.MsgOf PageModel)


router : Tea.RouterOf PageModel Msg (Tea.MsgOf PageModel)
router =
    derive Tea.Router PageModel
        |> Tea.mount PageMsg


view : PageModel -> Html Msg
view model =
    case model of
        HomePage sub ->
            Tea.viewUnion router #homePage (Home.view sub)

        EditorPage sub ->
            Tea.viewUnion router #editorPage (Editor.view sub)

        SettingsPage sub ->
            Tea.viewUnion router #settingsPage (Settings.view sub)
```

Notice that union-model slot names are automatically lower-camel-cased (`HomePage` becomes `#homePage`).
