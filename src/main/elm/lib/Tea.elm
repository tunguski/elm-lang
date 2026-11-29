module Tea exposing
    ( Component
    , ComponentWithOut
    , ComponentWithContext
    , Slot
    , UnionSlot
    , Router(..)
    , RouterBuilder(..)
    , ExplicitRouter(..)
    , ExplicitRouterBuilder(..)
    , RouterOf
    , ExplicitRouterOf
    , pure
    , noSubs
    , ignoreOut
    , dictComponent
    , maybeComponent
    , listComponent
    , mount
    , toBuilder
    , build
    , toExplicitBuilder
    , buildExplicit
    , update
    , tryUpdate
    , updateWith
    , subscriptions
    , explicitSubscriptions
    , view
    , viewUnion
    , explicitView
    , explicitViewUnion
    , initSlot
    , dispatchSlot
    , after
    , afterWith
    , before
    , withUpdate
    , withSubscriptions
    , withOut
    , withContext
    , override
    , afterExplicit
    , afterWithExplicit
    , beforeExplicit
    , withUpdateExplicit
    , withSubscriptionsExplicit
    , withOutExplicit
    , withContextExplicit
    , overrideExplicit
    , makeSlot
    , makeUnionSlot
    , runSlot
    , runUnionSlot
    , slotSubs
    , unionSlotSubs
    , makeRouter
    , makeExplicitRouter
    )

{-| Generic TEA (The Elm Architecture) composition and routing (requires `--ext=generics`).

Child modules register a `Tea.Component` instance once; parent modules derive a typed
router (`derive Tea.Router Model |> Tea.mount Child` using `Tea.MsgOf Model`, or
`derive Tea.ExplicitRouter ( Model, Msg )` for explicit wrapper constructors), then
optionally customize individual slots via `toBuilder` / `after` / `afterWith` / `before` /
`withOut` / `withUpdate` / `build`.
-}

import Dict exposing (Dict)
import Field exposing (Field)
import Html exposing (Html)


type alias Component model msg =
    { update : msg -> model -> ( model, Cmd msg )
    , subscriptions : model -> Sub msg
    }


type alias ComponentWithOut model msg outMsg =
    { update : msg -> model -> ( model, Cmd msg, Maybe outMsg )
    , subscriptions : model -> Sub msg
    }


{-| A child component whose `update` and `subscriptions` read a parent-supplied context `ctx`
(e.g. backend/config/editor files). Wire onto a slot via `Tea.withContext` / `Tea.withContextExplicit`. -}
type alias ComponentWithContext ctx model msg =
    { update : ctx -> msg -> model -> ( model, Cmd msg )
    , subscriptions : ctx -> model -> Sub msg
    }


{-| Wrap a pure `msg -> model -> model` update into a `Cmd`-returning update. -}
pure : (msg -> model -> model) -> msg -> model -> ( model, Cmd msg )
pure fn msg model =
    ( fn msg model, Cmd.none )


{-| Default empty subscriptions helper. -}
noSubs : model -> Sub msg
noSubs _ =
    Sub.none


{-| Adapt an `OutMsg`-returning update into a standard TEA update (ignoring `OutMsg` by default). -}
ignoreOut : (msg -> model -> ( model, Cmd msg, Maybe outMsg )) -> msg -> model -> ( model, Cmd msg )
ignoreOut fn msg model =
    let
        ( next, cmd, _ ) =
            fn msg model
    in
    ( next, cmd )


{-| Parameterized `Tea.Component` combinator for keyed collections (`Dict k child`). -}
dictComponent :
    Component child childMsg
    -> Component (Dict comparable child) ( comparable, childMsg )
dictComponent childComp =
    { update =
        \( key, subMsg ) dict ->
            case Dict.get key dict of
                Just child ->
                    let
                        ( nextChild, cmd ) =
                            childComp.update subMsg child
                    in
                    ( Dict.insert key nextChild dict
                    , Cmd.map (\m -> ( key, m )) cmd
                    )

                Nothing ->
                    ( dict, Cmd.none )
    , subscriptions =
        \dict ->
            dict
                |> Dict.toList
                |> List.map (\( key, child ) -> Sub.map (\m -> ( key, m )) (childComp.subscriptions child))
                |> Sub.batch
    }


{-| Parameterized `Tea.Component` combinator for optional child components (`Maybe child`). -}
maybeComponent : Component child childMsg -> Component (Maybe child) childMsg
maybeComponent childComp =
    { update =
        \subMsg maybeChild ->
            case maybeChild of
                Just child ->
                    let
                        ( nextChild, cmd ) =
                            childComp.update subMsg child
                    in
                    ( Just nextChild, cmd )

                Nothing ->
                    ( Nothing, Cmd.none )
    , subscriptions =
        \maybeChild ->
            case maybeChild of
                Just child ->
                    childComp.subscriptions child

                Nothing ->
                    Sub.none
    }



{-| Parameterized `Tea.Component` combinator for indexed lists of child components (`List child`). -}
listComponent : Component child childMsg -> Component (List child) ( Int, childMsg )
listComponent childComp =
    { update =
        \( idx, subMsg ) items ->
            let
                step i item ( acc, cmds ) =
                    if i == idx then
                        let
                            ( nextItem, cmd ) =
                                childComp.update subMsg item
                        in
                        ( nextItem :: acc, Cmd.map (\m -> ( idx, m )) cmd :: cmds )

                    else
                        ( item :: acc, cmds )

                go i xs acc cmds =
                    case xs of
                        [] ->
                            ( List.reverse acc, Cmd.batch (List.reverse cmds) )

                        x :: rest ->
                            let
                                ( acc2, cmds2 ) =
                                    step i x ( acc, cmds )
                            in
                            go (i + 1) rest acc2 cmds2
            in
            go 0 items [] []
    , subscriptions =
        \items ->
            items
                |> List.indexedMap (\i item -> Sub.map (\m -> ( i, m )) (childComp.subscriptions item))
                |> Sub.batch
    }


-- SLOTS & ROUTERS


type alias Slot parent parentMsg child childMsg routeMsg =
    { name : String
    , get : parent -> child
    , set : child -> parent -> parent
    , toParent : routeMsg -> parentMsg
    , wrap : childMsg -> routeMsg
    , update : childMsg -> child -> ( child, Cmd childMsg )
    , subscriptions : child -> Sub childMsg
    , onBefore : List (childMsg -> parent -> ( parent, Cmd parentMsg ))
    , onAfter : List (childMsg -> parent -> ( parent, Cmd parentMsg ))
    , onCustom : Maybe (childMsg -> parent -> ( parent, Cmd parentMsg ))
    }


type alias UnionSlot parent parentMsg child childMsg routeMsg =
    { name : String
    , ctor : child -> parent
    , toParent : routeMsg -> parentMsg
    , wrap : childMsg -> routeMsg
    , update : childMsg -> child -> ( child, Cmd childMsg )
    , subscriptions : child -> Sub childMsg
    }


type RouterBuilder parent parentMsg routeMsg slots
    = RouterBuilder
        { slots : slots
        , run : slots -> routeMsg -> parent -> ( parent, Cmd parentMsg )
        , subs : slots -> parent -> Sub parentMsg
        }


type Router parent parentMsg routeMsg slots
    = Router (RouterBuilder parent parentMsg routeMsg slots)


type ExplicitRouterBuilder parent parentMsg slots
    = ExplicitRouterBuilder
        { slots : slots
        , tryRun : slots -> parentMsg -> parent -> Maybe ( parent, Cmd parentMsg )
        , subs : slots -> parent -> Sub parentMsg
        }


type ExplicitRouter parent parentMsg slots
    = ExplicitRouter (ExplicitRouterBuilder parent parentMsg slots)


type alias RouterOf model msg =
    Router model msg (Tea.MsgOf model) (Tea.SlotsOf model msg (Tea.MsgOf model))


type alias ExplicitRouterOf model msg =
    ExplicitRouter model msg (Tea.SlotsOf model msg msg)



-- CONSTRUCTION & RUNTIME HELPERS (called by elaborated code)


makeSlot :
    (routeMsg -> parentMsg)
    -> Field parent child
    -> (childMsg -> routeMsg)
    -> Component child childMsg
    -> Slot parent parentMsg child childMsg routeMsg
makeSlot toParent f wrap comp =
    { name = f.name
    , get = f.get
    , set = f.set
    , toParent = toParent
    , wrap = wrap
    , update = comp.update
    , subscriptions = comp.subscriptions
    , onBefore = []
    , onAfter = []
    , onCustom = Nothing
    }


makeUnionSlot :
    (routeMsg -> parentMsg)
    -> String
    -> (child -> parent)
    -> (childMsg -> routeMsg)
    -> Component child childMsg
    -> UnionSlot parent parentMsg child childMsg routeMsg
makeUnionSlot toParent name ctor wrap comp =
    { name = name
    , ctor = ctor
    , toParent = toParent
    , wrap = wrap
    , update = comp.update
    , subscriptions = comp.subscriptions
    }


runHooks :
    List (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> childMsg
    -> ( parent, Cmd parentMsg )
    -> ( parent, Cmd parentMsg )
runHooks hooks subMsg ( model, cmd ) =
    case hooks of
        [] ->
            ( model, cmd )

        h :: rest ->
            let
                ( nextModel, nextCmd ) =
                    h subMsg model
            in
            runHooks rest subMsg ( nextModel, Cmd.batch [ cmd, nextCmd ] )


runSlot :
    slots
    -> Slot parent parentMsg child childMsg routeMsg
    -> childMsg
    -> parent
    -> ( parent, Cmd parentMsg )
runSlot _ slot subMsg model =
    let
        ( afterBefore, beforeCmd ) =
            runHooks slot.onBefore subMsg ( model, Cmd.none )

        ( afterMain, mainCmd ) =
            case slot.onCustom of
                Just customFn ->
                    customFn subMsg afterBefore

                Nothing ->
                    let
                        ( nextChild, childCmd ) =
                            slot.update subMsg (slot.get afterBefore)
                    in
                    ( slot.set nextChild afterBefore
                    , Cmd.map (\cm -> slot.toParent (slot.wrap cm)) childCmd
                    )
    in
    runHooks slot.onAfter subMsg ( afterMain, Cmd.batch [ beforeCmd, mainCmd ] )


runUnionSlot :
    UnionSlot parent parentMsg child childMsg routeMsg
    -> childMsg
    -> child
    -> parent
    -> ( parent, Cmd parentMsg )
runUnionSlot slot subMsg inner _ =
    let
        ( nextInner, childCmd ) =
            slot.update subMsg inner
    in
    ( slot.ctor nextInner
    , Cmd.map (\cm -> slot.toParent (slot.wrap cm)) childCmd
    )


slotSubs : Slot parent parentMsg child childMsg routeMsg -> parent -> Sub parentMsg
slotSubs slot model =
    Sub.map (\cm -> slot.toParent (slot.wrap cm)) (slot.subscriptions (slot.get model))


unionSlotSubs : UnionSlot parent parentMsg child childMsg routeMsg -> child -> Sub parentMsg
unionSlotSubs slot inner =
    Sub.map (\cm -> slot.toParent (slot.wrap cm)) (slot.subscriptions inner)


makeRouter :
    slots
    -> (slots -> routeMsg -> parent -> ( parent, Cmd parentMsg ))
    -> (slots -> parent -> Sub parentMsg)
    -> Router parent parentMsg routeMsg slots
makeRouter slots run subs =
    Router (RouterBuilder { slots = slots, run = run, subs = subs })


makeExplicitRouter :
    slots
    -> (slots -> parentMsg -> parent -> Maybe ( parent, Cmd parentMsg ))
    -> (slots -> parent -> Sub parentMsg)
    -> ExplicitRouter parent parentMsg slots
makeExplicitRouter slots tryRun subs =
    ExplicitRouter (ExplicitRouterBuilder { slots = slots, tryRun = tryRun, subs = subs })



-- PUBLIC API


mount : (routeMsg -> parentMsg) -> ((routeMsg -> parentMsg) -> r) -> r
mount toParent factory =
    factory toParent


toBuilder : Router parent parentMsg routeMsg slots -> RouterBuilder parent parentMsg routeMsg slots
toBuilder (Router b) =
    b


build : RouterBuilder parent parentMsg routeMsg slots -> Router parent parentMsg routeMsg slots
build b =
    Router b


toExplicitBuilder : ExplicitRouter parent parentMsg slots -> ExplicitRouterBuilder parent parentMsg slots
toExplicitBuilder (ExplicitRouter b) =
    b


buildExplicit : ExplicitRouterBuilder parent parentMsg slots -> ExplicitRouter parent parentMsg slots
buildExplicit b =
    ExplicitRouter b


update : Router parent parentMsg routeMsg slots -> routeMsg -> parent -> ( parent, Cmd parentMsg )
update (Router (RouterBuilder r)) msg model =
    r.run r.slots msg model


tryUpdate : ExplicitRouter parent parentMsg slots -> parentMsg -> parent -> Maybe ( parent, Cmd parentMsg )
tryUpdate (ExplicitRouter (ExplicitRouterBuilder r)) msg model =
    r.tryRun r.slots msg model


updateWith :
    ExplicitRouter parent parentMsg slots
    -> (parentMsg -> parent -> ( parent, Cmd parentMsg ))
    -> parentMsg
    -> parent
    -> ( parent, Cmd parentMsg )
updateWith router fallback msg model =
    case tryUpdate router msg model of
        Just res ->
            res

        Nothing ->
            fallback msg model


subscriptions : Router parent parentMsg routeMsg slots -> parent -> Sub parentMsg
subscriptions (Router (RouterBuilder r)) model =
    r.subs r.slots model


explicitSubscriptions : ExplicitRouter parent parentMsg slots -> parent -> Sub parentMsg
explicitSubscriptions (ExplicitRouter (ExplicitRouterBuilder r)) model =
    r.subs r.slots model


view :
    Router parent parentMsg routeMsg slots
    -> Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (child -> Html childMsg)
    -> parent
    -> Html parentMsg
view (Router (RouterBuilder r)) slotField childView model =
    let
        slot =
            slotField.get r.slots
    in
    Html.map (\cm -> slot.toParent (slot.wrap cm)) (childView (slot.get model))


{-| Map a child view rendered for a matched union-model variant into `Html parentMsg`. -}
viewUnion :
    Router parent parentMsg routeMsg slots
    -> Field slots (UnionSlot parent parentMsg child childMsg routeMsg)
    -> Html childMsg
    -> Html parentMsg
viewUnion (Router (RouterBuilder r)) slotField html =
    let
        slot =
            slotField.get r.slots
    in
    Html.map (\cm -> slot.toParent (slot.wrap cm)) html


explicitView :
    ExplicitRouter parent parentMsg slots
    -> Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (child -> Html childMsg)
    -> parent
    -> Html parentMsg
explicitView (ExplicitRouter (ExplicitRouterBuilder r)) slotField childView model =
    let
        slot =
            slotField.get r.slots
    in
    Html.map (\cm -> slot.toParent (slot.wrap cm)) (childView (slot.get model))


{-| Map a child view rendered for a matched union-model variant into `Html parentMsg` for an `ExplicitRouter`. -}
explicitViewUnion :
    ExplicitRouter parent parentMsg slots
    -> Field slots (UnionSlot parent parentMsg child childMsg parentMsg)
    -> Html childMsg
    -> Html parentMsg
explicitViewUnion (ExplicitRouter (ExplicitRouterBuilder r)) slotField html =
    let
        slot =
            slotField.get r.slots
    in
    Html.map (\cm -> slot.toParent (slot.wrap cm)) html


initSlot :
    Router parent parentMsg routeMsg slots
    -> Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> ( child, Cmd childMsg )
    -> ( child, Cmd parentMsg )
initSlot (Router (RouterBuilder r)) slotField ( child, childCmd ) =
    let
        slot =
            slotField.get r.slots
    in
    ( child, Cmd.map (\cm -> slot.toParent (slot.wrap cm)) childCmd )


{-| Dispatch a message directly into another slot (e.g. from inside `afterWith`), updating its
model slice and mapping its `Cmd` to `parentMsg`. -}
dispatchSlot :
    slots
    -> Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> childMsg
    -> parent
    -> ( parent, Cmd parentMsg )
dispatchSlot slots slotField childMsg model =
    runSlot slots (slotField.get slots) childMsg model



-- BUILDER MODIFIERS (RouterBuilder)


modifySlot :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (Slot parent parentMsg child childMsg routeMsg -> Slot parent parentMsg child childMsg routeMsg)
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
modifySlot f fn (RouterBuilder b) =
    RouterBuilder { b | slots = f.set (fn (f.get b.slots)) b.slots }


after :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
after f hook =
    modifySlot f (\s -> { s | onAfter = s.onAfter ++ [ hook ] })


afterWith :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (slots -> childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
afterWith f hook (RouterBuilder b) =
    let
        s =
            f.get b.slots

        updated =
            { s | onAfter = s.onAfter ++ [ hook b.slots ] }
    in
    RouterBuilder { b | slots = f.set updated b.slots }


before :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
before f hook =
    modifySlot f (\s -> { s | onBefore = s.onBefore ++ [ hook ] })


withUpdate :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (childMsg -> child -> ( child, Cmd childMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
withUpdate f upd =
    modifySlot f (\s -> { s | update = upd })


withSubscriptions :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (child -> Sub childMsg)
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
withSubscriptions f subs =
    modifySlot f (\s -> { s | subscriptions = subs })


{-| Wire an `OutMsg`-style child component (`ComponentWithOut`) onto a slot: runs the child's
update once, stores the updated child model, maps its `Cmd`, and if `Just outMsg`, runs the
parent's `onOut` handler and batches both `Cmd`s. -}
withOut :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> ComponentWithOut child childMsg outMsg
    -> (outMsg -> parent -> ( parent, Cmd parentMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
withOut f comp onOut =
    modifySlot f
        (\s ->
            { s
                | subscriptions = comp.subscriptions
                , onCustom =
                    Just
                        (\subMsg model ->
                            let
                                ( nextChild, childCmd, maybeOut ) =
                                    comp.update subMsg (s.get model)

                                mappedCmd =
                                    Cmd.map (\cm -> s.toParent (s.wrap cm)) childCmd

                                withChild =
                                    s.set nextChild model
                            in
                            case maybeOut of
                                Just outMsg ->
                                    let
                                        ( afterOut, outCmd ) =
                                            onOut outMsg withChild
                                    in
                                    ( afterOut, Cmd.batch [ mappedCmd, outCmd ] )

                                Nothing ->
                                    ( withChild, mappedCmd )
                        )
            }
        )


{-| Wire a context-reading child component (`ComponentWithContext`) onto a slot, extracting the
read-only `ctx` from the parent model on every `update` and `subscriptions` call. -}
withContext :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (parent -> ctx)
    -> ComponentWithContext ctx child childMsg
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
withContext f getCtx comp (RouterBuilder b) =
    let
        s =
            f.get b.slots

        updatedSlot =
            { s
                | onCustom =
                    Just
                        (\subMsg model ->
                            let
                                ( nextChild, childCmd ) =
                                    comp.update (getCtx model) subMsg (s.get model)
                            in
                            ( s.set nextChild model
                            , Cmd.map (\cm -> s.toParent (s.wrap cm)) childCmd
                            )
                        )
            }
    in
    RouterBuilder
        { b
            | slots = f.set updatedSlot b.slots
            , subs =
                \slots model ->
                    Sub.batch
                        [ b.subs slots model
                        , Sub.map (\cm -> updatedSlot.toParent (updatedSlot.wrap cm))
                            (comp.subscriptions (getCtx model) (updatedSlot.get model))
                        ]
        }


override :
    Field slots (Slot parent parentMsg child childMsg routeMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> RouterBuilder parent parentMsg routeMsg slots
    -> RouterBuilder parent parentMsg routeMsg slots
override f customFn =
    modifySlot f (\s -> { s | onCustom = Just customFn })



-- BUILDER MODIFIERS (ExplicitRouterBuilder)


modifyExplicitSlot :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (Slot parent parentMsg child childMsg parentMsg -> Slot parent parentMsg child childMsg parentMsg)
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
modifyExplicitSlot f fn (ExplicitRouterBuilder b) =
    ExplicitRouterBuilder { b | slots = f.set (fn (f.get b.slots)) b.slots }


afterExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
afterExplicit f hook =
    modifyExplicitSlot f (\s -> { s | onAfter = s.onAfter ++ [ hook ] })


afterWithExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (slots -> childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
afterWithExplicit f hook (ExplicitRouterBuilder b) =
    let
        s =
            f.get b.slots

        updated =
            { s | onAfter = s.onAfter ++ [ hook b.slots ] }
    in
    ExplicitRouterBuilder { b | slots = f.set updated b.slots }


beforeExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
beforeExplicit f hook =
    modifyExplicitSlot f (\s -> { s | onBefore = s.onBefore ++ [ hook ] })


withUpdateExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (childMsg -> child -> ( child, Cmd childMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
withUpdateExplicit f upd =
    modifyExplicitSlot f (\s -> { s | update = upd })


withSubscriptionsExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (child -> Sub childMsg)
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
withSubscriptionsExplicit f subs =
    modifyExplicitSlot f (\s -> { s | subscriptions = subs })


withOutExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> ComponentWithOut child childMsg outMsg
    -> (outMsg -> parent -> ( parent, Cmd parentMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
withOutExplicit f comp onOut =
    modifyExplicitSlot f
        (\s ->
            { s
                | subscriptions = comp.subscriptions
                , onCustom =
                    Just
                        (\subMsg model ->
                            let
                                ( nextChild, childCmd, maybeOut ) =
                                    comp.update subMsg (s.get model)

                                mappedCmd =
                                    Cmd.map (\cm -> s.toParent (s.wrap cm)) childCmd

                                withChild =
                                    s.set nextChild model
                            in
                            case maybeOut of
                                Just outMsg ->
                                    let
                                        ( afterOut, outCmd ) =
                                            onOut outMsg withChild
                                    in
                                    ( afterOut, Cmd.batch [ mappedCmd, outCmd ] )

                                Nothing ->
                                    ( withChild, mappedCmd )
                        )
            }
        )


{-| Wire a context-reading child component (`ComponentWithContext`) onto an `ExplicitRouter` slot. -}
withContextExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (parent -> ctx)
    -> ComponentWithContext ctx child childMsg
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
withContextExplicit f getCtx comp (ExplicitRouterBuilder b) =
    let
        s =
            f.get b.slots

        updatedSlot =
            { s
                | onCustom =
                    Just
                        (\subMsg model ->
                            let
                                ( nextChild, childCmd ) =
                                    comp.update (getCtx model) subMsg (s.get model)
                            in
                            ( s.set nextChild model
                            , Cmd.map (\cm -> s.toParent (s.wrap cm)) childCmd
                            )
                        )
            }
    in
    ExplicitRouterBuilder
        { b
            | slots = f.set updatedSlot b.slots
            , subs =
                \slots model ->
                    Sub.batch
                        [ b.subs slots model
                        , Sub.map (\cm -> updatedSlot.toParent (updatedSlot.wrap cm))
                            (comp.subscriptions (getCtx model) (updatedSlot.get model))
                        ]
        }


overrideExplicit :
    Field slots (Slot parent parentMsg child childMsg parentMsg)
    -> (childMsg -> parent -> ( parent, Cmd parentMsg ))
    -> ExplicitRouterBuilder parent parentMsg slots
    -> ExplicitRouterBuilder parent parentMsg slots
overrideExplicit f customFn =
    modifyExplicitSlot f (\s -> { s | onCustom = Just customFn })



-- PROTOCOLS & BUILT-IN CONTAINER INSTANCES


protocol Component model where
    type Msg
    update : Msg -> model -> ( model, Cmd Msg )
    subscriptions : model -> Sub Msg


protocol Router model where
    kind = teaRouter


protocol ExplicitRouter pair where
    kind = teaExplicitRouter


instance Component (Dict comparable child) where
    type Msg = ( comparable, Tea.Msg child )
    value = dictComponent


instance Component (Maybe child) where
    type Msg = Tea.Msg child
    value = maybeComponent


instance Component (List child) where
    type Msg = ( Int, Tea.Msg child )
    value = listComponent
