module Form.Editor exposing
    ( Widget
    , FieldSpec
    , RecordEditor(..)
    , RecordEditorBuilder(..)
    , EditorOf
    , BuilderOf
    , customWidget
    , stringWidget
    , intWidget
    , floatWidget
    , boolWidget
    , maybeStringWidget
    , toBuilder
    , build
    , view
    , label
    , placeholder
    , range
    , intRange
    , color
    , textarea
    , select
    , hide
    , withWidget
    , initField
    , compileStart
    , compileField
    , compileFinish
    , wrapRecord
    )

{-| Declarative builder-style HTML form / inspector generator for records (requires `--ext=generics`).

Usage:

    editor : Form.Editor.EditorOf Settings
    editor =
        derive Form.Editor.EditorOf Settings
            |> Form.Editor.toBuilder
            |> Form.Editor.label #freqX "X Frequency"
            |> Form.Editor.intRange #freqX 1 12 1
            |> Form.Editor.range #phase 0 6.28 0.01
            |> Form.Editor.color #stroke
            |> Form.Editor.hide #internalId
            |> Form.Editor.build

    html = Form.Editor.view editor SetSettings model.settings
-}

import Field exposing (Field)
import Html exposing (Html, div, input, option, span, text)
import Html.Attributes as HA
import Html.Events as HE


type Widget a
    = Widget (String -> String -> a -> (a -> msg) -> Html msg)


customWidget : (String -> String -> a -> (a -> msg) -> Html msg) -> Widget a
customWidget =
    Widget


stringWidget : Widget String
stringWidget =
    Widget
        (\lbl ph val onChange ->
            div [ HA.class "form-field" ]
                [ Html.label [ HA.class "form-label" ] [ text lbl ]
                , input
                    [ HA.type_ "text"
                    , HA.class "form-input"
                    , HA.placeholder ph
                    , HA.value val
                    , HE.onInput onChange
                    ]
                    []
                ]
        )


intWidget : Widget Int
intWidget =
    Widget
        (\lbl ph val onChange ->
            div [ HA.class "form-field" ]
                [ Html.label [ HA.class "form-label" ] [ text lbl ]
                , input
                    [ HA.type_ "number"
                    , HA.class "form-input"
                    , HA.placeholder ph
                    , HA.value (String.fromInt val)
                    , HE.onInput (\s -> onChange (String.toInt s |> Maybe.withDefault val))
                    ]
                    []
                ]
        )


floatWidget : Widget Float
floatWidget =
    Widget
        (\lbl ph val onChange ->
            div [ HA.class "form-field" ]
                [ Html.label [ HA.class "form-label" ] [ text lbl ]
                , input
                    [ HA.type_ "number"
                    , HA.step "any"
                    , HA.class "form-input"
                    , HA.placeholder ph
                    , HA.value (String.fromFloat val)
                    , HE.onInput (\s -> onChange (String.toFloat s |> Maybe.withDefault val))
                    ]
                    []
                ]
        )


boolWidget : Widget Bool
boolWidget =
    Widget
        (\lbl _ val onChange ->
            Html.label [ HA.class "form-field form-check" ]
                [ input
                    [ HA.type_ "checkbox"
                    , HA.checked val
                    , HE.onCheck onChange
                    ]
                    []
                , span [ HA.class "form-label" ] [ text lbl ]
                ]
        )


maybeStringWidget : Widget (Maybe String)
maybeStringWidget =
    Widget
        (\lbl ph val onChange ->
            div [ HA.class "form-field" ]
                [ Html.label [ HA.class "form-label" ] [ text lbl ]
                , input
                    [ HA.type_ "text"
                    , HA.class "form-input"
                    , HA.placeholder ph
                    , HA.value (Maybe.withDefault "" val)
                    , HE.onInput
                        (\s ->
                            if s == "" then
                                onChange Nothing

                            else
                                onChange (Just s)
                        )
                    ]
                    []
                ]
        )


type alias FieldSpec r a =
    { elmName : String
    , label : String
    , placeholder : String
    , hidden : Bool
    , get : r -> a
    , set : a -> r -> r
    , render : String -> String -> a -> (a -> r) -> Html r
    }


type RecordEditorBuilder r fields
    = RecordEditorBuilder
        { fields : fields
        , compile : fields -> (r -> List (Html r))
        }


type RecordEditor r fields
    = RecordEditor (RecordEditorBuilder r fields)


type alias EditorOf r =
    RecordEditor r (Fields FieldSpec r)


type alias BuilderOf r =
    RecordEditorBuilder r (Fields FieldSpec r)


initField : Field r a -> Widget a -> FieldSpec r a
initField f (Widget renderFn) =
    { elmName = f.name
    , label = f.name
    , placeholder = ""
    , hidden = False
    , get = f.get
    , set = f.set
    , render = renderFn
    }


compileStart : ctor -> List (r -> Maybe (Html r))
compileStart _ =
    []


compileField : FieldSpec r a -> List (r -> Maybe (Html r)) -> List (r -> Maybe (Html r))
compileField fs acc =
    acc
        ++ [ \r ->
                if fs.hidden then
                    Nothing

                else
                    Just (fs.render fs.label fs.placeholder (fs.get r) (\v -> fs.set v r))
           ]


compileFinish : List (r -> Maybe (Html r)) -> (r -> List (Html r))
compileFinish fns r =
    List.filterMap (\fn -> fn r) fns


wrapRecord : fields -> (fields -> (r -> List (Html r))) -> RecordEditor r fields
wrapRecord fields compile =
    RecordEditor (RecordEditorBuilder { fields = fields, compile = compile })


toBuilder : RecordEditor r fields -> RecordEditorBuilder r fields
toBuilder (RecordEditor b) =
    b


build : RecordEditorBuilder r fields -> RecordEditor r fields
build =
    RecordEditor


modify :
    Field fields (FieldSpec r a)
    -> (FieldSpec r a -> FieldSpec r a)
    -> RecordEditorBuilder r fields
    -> RecordEditorBuilder r fields
modify f fn (RecordEditorBuilder b) =
    RecordEditorBuilder { b | fields = f.set (fn (f.get b.fields)) b.fields }


label : Field fields (FieldSpec r a) -> String -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
label f lbl =
    modify f (\fs -> { fs | label = lbl })


placeholder : Field fields (FieldSpec r a) -> String -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
placeholder f ph =
    modify f (\fs -> { fs | placeholder = ph })


hide : Field fields (FieldSpec r a) -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
hide f =
    modify f (\fs -> { fs | hidden = True })


withWidget : Field fields (FieldSpec r a) -> Widget a -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
withWidget f (Widget renderFn) =
    modify f (\fs -> { fs | render = renderFn })


range :
    Field fields (FieldSpec r Float)
    -> Float
    -> Float
    -> Float
    -> RecordEditorBuilder r fields
    -> RecordEditorBuilder r fields
range f lo hi stepBy =
    modify f
        (\fs ->
            { fs
                | render =
                    \lbl _ val onChange ->
                        div [ HA.class "form-field form-range" ]
                            [ div [ HA.class "form-range-head" ]
                                [ span [ HA.class "form-label" ] [ text lbl ]
                                , span [ HA.class "form-value" ] [ text (String.fromFloat val) ]
                                ]
                            , input
                                [ HA.type_ "range"
                                , HA.min (String.fromFloat lo)
                                , HA.max (String.fromFloat hi)
                                , HA.step (String.fromFloat stepBy)
                                , HA.value (String.fromFloat val)
                                , HE.onInput (\s -> onChange (String.toFloat s |> Maybe.withDefault val))
                                ]
                                []
                            ]
            }
        )


intRange :
    Field fields (FieldSpec r Int)
    -> Int
    -> Int
    -> Int
    -> RecordEditorBuilder r fields
    -> RecordEditorBuilder r fields
intRange f lo hi stepBy =
    modify f
        (\fs ->
            { fs
                | render =
                    \lbl _ val onChange ->
                        div [ HA.class "form-field form-range" ]
                            [ div [ HA.class "form-range-head" ]
                                [ span [ HA.class "form-label" ] [ text lbl ]
                                , span [ HA.class "form-value" ] [ text (String.fromInt val) ]
                                ]
                            , input
                                [ HA.type_ "range"
                                , HA.min (String.fromInt lo)
                                , HA.max (String.fromInt hi)
                                , HA.step (String.fromInt stepBy)
                                , HA.value (String.fromInt val)
                                , HE.onInput (\s -> onChange (String.toFloat s |> Maybe.map round |> Maybe.withDefault val))
                                ]
                                []
                            ]
            }
        )


color : Field fields (FieldSpec r String) -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
color f =
    modify f
        (\fs ->
            { fs
                | render =
                    \lbl _ val onChange ->
                        div [ HA.class "form-field form-color" ]
                            [ Html.label [ HA.class "form-label" ] [ text lbl ]
                            , input [ HA.type_ "color", HA.value val, HE.onInput onChange ] []
                            ]
            }
        )


textarea : Field fields (FieldSpec r String) -> Int -> RecordEditorBuilder r fields -> RecordEditorBuilder r fields
textarea f rows =
    modify f
        (\fs ->
            { fs
                | render =
                    \lbl ph val onChange ->
                        div [ HA.class "form-field" ]
                            [ Html.label [ HA.class "form-label" ] [ text lbl ]
                            , Html.textarea
                                [ HA.class "form-textarea"
                                , HA.rows rows
                                , HA.placeholder ph
                                , HA.value val
                                , HE.onInput onChange
                                ]
                                []
                            ]
            }
        )


select :
    Field fields (FieldSpec r String)
    -> List ( String, String )
    -> RecordEditorBuilder r fields
    -> RecordEditorBuilder r fields
select f options =
    modify f
        (\fs ->
            { fs
                | render =
                    \lbl _ val onChange ->
                        div [ HA.class "form-field" ]
                            [ Html.label [ HA.class "form-label" ] [ text lbl ]
                            , Html.select [ HA.class "form-select", HE.onInput onChange ]
                                (List.map
                                    (\( optVal, optLbl ) ->
                                        option [ HA.value optVal, HA.selected (optVal == val) ] [ text optLbl ]
                                    )
                                    options
                                )
                            ]
            }
        )


{-| Render the derived editor form for a record value, emitting `toMsg updatedRecord` on every change. -}
view : RecordEditor r fields -> (r -> msg) -> r -> Html msg
view (RecordEditor (RecordEditorBuilder b)) toMsg rec =
    Html.map toMsg (div [ HA.class "form-editor" ] (b.compile b.fields rec))


protocol Widget a where
    kind = leaf


protocol EditorOf r where
    fieldProtocol = Widget
    initField = initField
    compileStart = compileStart
    compileField = compileField
    compileFinish = compileFinish
    wrapRecord = wrapRecord


instance Widget String = stringWidget
instance Widget Int = intWidget
instance Widget Float = floatWidget
instance Widget Bool = boolWidget
instance Widget (Maybe String) = maybeStringWidget
