package pl.matsuo.elm.generics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import pl.matsuo.elm.codegen.js.JsCompiler;
import pl.matsuo.elm.codegen.ts.FrameworkTarget;
import pl.matsuo.elm.codegen.ts.TsPrinter;
import pl.matsuo.elm.codegen.ts.TsProject;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.interp.Project;
import pl.matsuo.elm.parser.Parser;
import pl.matsuo.elm.types.TypeChecker;

/**
 * End-to-end tests for generic TEA composition ({@code Tea.Component}, {@code Tea.MsgOf},
 * {@code Tea.Router}, {@code Tea.ExplicitRouter}, {@code Tea.ComponentWithOut}, {@code Dict}/{@code
 * Maybe} dynamic panels, sum-type dispatch, {@code elm expand}, and JS/TS codegen).
 */
class TeaCompositionTest {

  private static final String PANEL_SRC =
      """
      module Panel exposing (Model, Msg(..), init, update, view, subscriptions)

      import Html exposing (Html, button, div, span, text)
      import Html.Events exposing (onClick)
      import Tea

      type alias Model =
          { count : Int
          , label : String
          }

      type Msg
          = Inc
          | Dec
          | Reset Int

      init : String -> Model
      init label =
          { count = 0, label = label }

      update : Msg -> Model -> ( Model, Cmd Msg )
      update msg model =
          case msg of
              Inc ->
                  ( { model | count = model.count + 1 }, Cmd.none )

              Dec ->
                  ( { model | count = model.count - 1 }, Cmd.none )

              Reset n ->
                  ( { model | count = n }, Cmd.none )

      subscriptions : Model -> Sub Msg
      subscriptions _ =
          Sub.none

      view : Model -> Html Msg
      view model =
          div []
              [ span [] [ text (model.label ++ ":" ++ String.fromInt model.count) ]
              , button [ onClick Inc ] [ text "+" ]
              ]

      instance Tea.Component Model where
          type Msg = Msg
          update = update
          subscriptions = subscriptions
      """;

  private static final String PICKER_SRC =
      """
      module Picker exposing (Model, Msg(..), OutMsg(..), init, update, componentWithOut)

      import Tea

      type alias Model =
          { current : String
          }

      type Msg
          = Pick String
          | Clear

      type OutMsg
          = Selected String
          | Cleared

      init : Model
      init =
          { current = "" }

      update : Msg -> Model -> ( Model, Cmd Msg, Maybe OutMsg )
      update msg model =
          case msg of
              Pick s ->
                  ( { model | current = s }, Cmd.none, Just (Selected s) )

              Clear ->
                  ( { model | current = "" }, Cmd.none, Just Cleared )

      componentWithOut : Tea.ComponentWithOut Model Msg OutMsg
      componentWithOut =
          { update = update
          , subscriptions = Tea.noSubs
          }

      instance Tea.Component Model where
          type Msg = Msg
          update = Tea.ignoreOut update
          subscriptions = Tea.noSubs
      """;

  @Test
  void twoPanelsPlusOutMsgComponentAndCrossPanelDispatchViaMsgOf() {
    String appSrc =
        """
        module SplitApp exposing (..)

        import Html exposing (Html, div, h1, text)
        import Panel
        import Picker
        import Tea

        type alias Model =
            { left : Panel.Model
            , right : Panel.Model
            , picker : Picker.Model
            , title : String
            }

        type Msg
            = SetTitle String
            | Child (Tea.MsgOf Model)

        initModel : Model
        initModel =
            { left = Panel.init "L"
            , right = Panel.init "R"
            , picker = Picker.init
            , title = "start"
            }

        router : Tea.RouterOf Model Msg
        router =
            derive Tea.Router Model
                |> Tea.mount Child
                |> Tea.toBuilder
                -- Cross-panel reaction: when left increments, also increment right & update title!
                |> Tea.afterWith #left
                    (\\slots subMsg model ->
                        case subMsg of
                            Panel.Inc ->
                                Tea.dispatchSlot slots #right Panel.Inc
                                    { model | title = "synced:" ++ String.fromInt model.left.count }

                            _ ->
                                ( model, Cmd.none )
                    )
                -- OutMsg-style child component wired via Tea.withOut!
                |> Tea.withOut #picker Picker.componentWithOut
                    (\\outMsg model ->
                        case outMsg of
                            Picker.Selected s ->
                                ( { model | title = "picked:" ++ s }, Cmd.none )

                            Picker.Cleared ->
                                ( { model | title = "cleared" }, Cmd.none )
                    )
                |> Tea.build

        update : Msg -> Model -> ( Model, Cmd Msg )
        update msg model =
            case msg of
                SetTitle t ->
                    ( { model | title = t }, Cmd.none )

                Child childMsg ->
                    Tea.update router childMsg model

        subscriptions : Model -> Sub Msg
        subscriptions model =
            Tea.subscriptions router model

        view : Model -> Html Msg
        view model =
            div []
                [ h1 [] [ text model.title ]
                , Tea.view router #left Panel.view model
                , Tea.view router #right Panel.view model
                ]

        -- Exercise routing directly via the typed slots!
        stepMsg : Msg -> Model -> Model
        stepMsg msg m =
            Tuple.first (update msg m)

        sendLeft : Panel.Msg -> Model -> Model
        sendLeft pm m =
            case router of
                Tea.Router (Tea.RouterBuilder b) ->
                    stepMsg (Child (b.slots.left.wrap pm)) m

        sendRight : Panel.Msg -> Model -> Model
        sendRight pm m =
            case router of
                Tea.Router (Tea.RouterBuilder b) ->
                    stepMsg (Child (b.slots.right.wrap pm)) m

        sendPicker : Picker.Msg -> Model -> Model
        sendPicker pm m =
            case router of
                Tea.Router (Tea.RouterBuilder b) ->
                    stepMsg (Child (b.slots.picker.wrap pm)) m

        afterLeftInc : Model
        afterLeftInc =
            initModel
                |> sendLeft Panel.Inc
                |> sendLeft Panel.Inc

        afterRightOnly : Model
        afterRightOnly =
            initModel |> sendRight (Panel.Reset 10)

        afterPicker : Model
        afterPicker =
            initModel |> sendPicker (Picker.Pick "alpha")

        leftCount : Int
        leftCount =
            afterLeftInc.left.count

        rightSyncedCount : Int
        rightSyncedCount =
            afterLeftInc.right.count

        syncedTitle : String
        syncedTitle =
            afterLeftInc.title

        rightOnlyCounts : ( Int, Int )
        rightOnlyCounts =
            ( afterRightOnly.left.count, afterRightOnly.right.count )

        pickedTitle : String
        pickedTitle =
            afterPicker.title

        pickedCurrent : String
        pickedCurrent =
            afterPicker.picker.current
        """;

    TypeChecker.checkProject(Extensions.GENERICS, PANEL_SRC, PICKER_SRC, appSrc);
    Project p = Project.load(Extensions.GENERICS, PANEL_SRC, PICKER_SRC, appSrc);

    assertEquals(2L, p.value("SplitApp", "leftCount"));
    assertEquals(2L, p.value("SplitApp", "rightSyncedCount"));
    assertEquals("synced:2", p.value("SplitApp", "syncedTitle"));
    assertEquals("(0, 10)", p.value("SplitApp", "rightOnlyCounts").toString());
    assertEquals("picked:alpha", p.value("SplitApp", "pickedTitle"));
    assertEquals("alpha", p.value("SplitApp", "pickedCurrent"));

    // Verify `elm expand` produces clean standard Elm without derive/#field/Tea.MsgOf!
    String expanded =
        GenericElaborator.expandToSource(appSrc, List.of(PANEL_SRC, PICKER_SRC), Extensions.GENERICS);
    assertFalse(expanded.contains("derive "));
    assertFalse(expanded.contains("#left"));
    assertNotNull(Parser.parseModule(expanded, Extensions.STANDARD));

    // Verify JS & TypeScript backends compile the multi-module TEA app cleanly!
    String js = JsCompiler.declarationsScriptWithDomProject(Extensions.GENERICS, PANEL_SRC, PICKER_SRC, appSrc);
    assertTrue(js.contains("SplitApp"));
    TsProject.Output ts =
        TsProject.build(
            List.of(PANEL_SRC, PICKER_SRC, appSrc),
            new TsProject.Options(
                TsPrinter.Lang.TS, FrameworkTarget.REACT, "split-app", null, Extensions.GENERICS));
    assertTrue(ts.files().containsKey("src/SplitApp.ts"));
  }

  @Test
  void explicitRouterSupportsExplicitMsgConstructorsAndBuilderOverrides() {
    String appSrc =
        """
        module ExplicitApp exposing (..)

        import Panel
        import Tea

        type alias Model =
            { left : Panel.Model
            , right : Panel.Model
            , note : String
            }

        type Msg
            = Left Panel.Msg
            | Right Panel.Msg
            | SetNote String

        router : Tea.ExplicitRouterOf Model Msg
        router =
            derive Tea.ExplicitRouter ( Model, Msg )
                |> Tea.toExplicitBuilder
                |> Tea.afterExplicit #right (\\_ m -> ( { m | note = "right-updated" }, Cmd.none ))
                |> Tea.buildExplicit

        update : Msg -> Model -> ( Model, Cmd Msg )
        update =
            Tea.updateWith router
                (\\msg model ->
                    case msg of
                        SetNote s ->
                            ( { model | note = s }, Cmd.none )

                        _ ->
                            ( model, Cmd.none )
                )

        initial : Model
        initial =
            { left = Panel.init "L", right = Panel.init "R", note = "" }

        finalModel : Model
        finalModel =
            initial
                |> (\\m -> Tuple.first (update (Left Panel.Inc) m))
                |> (\\m -> Tuple.first (update (Right (Panel.Reset 5)) m))
                |> (\\m -> Tuple.first (update (Left Panel.Inc) m))

        summary : ( Int, Int, String )
        summary =
            ( finalModel.left.count, finalModel.right.count, finalModel.note )
        """;

    TypeChecker.checkProject(Extensions.GENERICS, PANEL_SRC, appSrc);
    Project p = Project.load(Extensions.GENERICS, PANEL_SRC, appSrc);
    assertEquals("(2, 5, right-updated)", p.value("ExplicitApp", "summary").toString());
  }

  @Test
  void dynamicDictAndMaybePanelsAndUnionDocDispatchWorkGenerically() {
    String appSrc =
        """
        module DynamicApp exposing (..)

        import Dict exposing (Dict)
        import Panel
        import Tea

        type alias Model =
            { tabs : Dict String Panel.Model
            , modal : Maybe Panel.Model
            }

        type Msg
            = Child (Tea.MsgOf Model)

        router : Tea.RouterOf Model Msg
        router =
            derive Tea.Router Model |> Tea.mount Child

        initial : Model
        initial =
            { tabs = Dict.fromList [ ( "t1", Panel.init "Tab1" ), ( "t2", Panel.init "Tab2" ) ]
            , modal = Just (Panel.init "Modal")
            }

        afterUpdates : Model
        afterUpdates =
            case router of
                Tea.Router (Tea.RouterBuilder b) ->
                    initial
                        |> (\\m -> Tuple.first (Tea.update router (b.slots.tabs.wrap ( "t2", Panel.Reset 42 )) m))
                        |> (\\m -> Tuple.first (Tea.update router (b.slots.modal.wrap Panel.Inc) m))

        t1Count : Int
        t1Count =
            Dict.get "t1" afterUpdates.tabs |> Maybe.map .count |> Maybe.withDefault -1

        t2Count : Int
        t2Count =
            Dict.get "t2" afterUpdates.tabs |> Maybe.map .count |> Maybe.withDefault -1

        modalCount : Int
        modalCount =
            afterUpdates.modal |> Maybe.map .count |> Maybe.withDefault -1

        -- Sum-type (union) dispatch like StudioDoc!
        type Doc
            = Primary Panel.Model
            | Secondary Panel.Model

        type DocMsg
            = DocChild (Tea.MsgOf Doc)

        docRouter =
            derive Tea.Router Doc |> Tea.mount DocChild

        updatedDoc : Int
        updatedDoc =
            case docRouter of
                Tea.Router (Tea.RouterBuilder b) ->
                    case Tuple.first (Tea.update docRouter (b.slots.primary.wrap (Panel.Reset 9)) (Primary (Panel.init "P"))) of
                        Primary pm -> pm.count
                        Secondary _ -> -1
        """;

    TypeChecker.checkProject(Extensions.GENERICS, PANEL_SRC, appSrc);
    Project p = Project.load(Extensions.GENERICS, PANEL_SRC, appSrc);
    assertEquals(0L, p.value("DynamicApp", "t1Count"));
    assertEquals(42L, p.value("DynamicApp", "t2Count"));
    assertEquals(1L, p.value("DynamicApp", "modalCount"));
    assertEquals(9L, p.value("DynamicApp", "updatedDoc"));
  }

  @Test
  void nonComponentMaybeAndDictFieldsAreSkippedAndLocalInstancesOrderBeforeDerive() {
    String helperSrc =
        """
        module Helper exposing (Doc, HelperMsg(..), config)

        type alias Doc =
            { n : Int }

        type HelperMsg
            = Bump

        config : { updateDoc : HelperMsg -> Doc -> Doc }
        config =
            { updateDoc = \\Bump d -> { d | n = d.n + 1 } }
        """;

    String appSrc =
        """
        module MixedApp exposing (..)

        import Dict exposing (Dict)
        import Helper
        import Html exposing (Html)
        import Panel
        import Tea

        -- Local instance references qualified `Helper.config` while this module ALSO defines `config`
        -- referencing `docRouter` — exercises SCC ordering of local instances before `derive`.
        instance Tea.Component Helper.Doc where
            type Msg = Helper.HelperMsg
            update = Tea.pure Helper.config.updateDoc
            subscriptions = Tea.noSubs

        type alias Model =
            { selected : Maybe String
            , events : Dict String (List Int)
            , panel : Panel.Model
            }

        type Msg
            = Child (Tea.MsgOf Model)

        router : Tea.RouterOf Model Msg
        router =
            derive Tea.Router Model |> Tea.mount Child

        type UnionDoc
            = OnlyDoc Helper.Doc

        type UnionMsg
            = UChild (Tea.MsgOf UnionDoc)

        docRouter : Tea.RouterOf UnionDoc UnionMsg
        docRouter =
            derive Tea.Router UnionDoc |> Tea.mount UChild

        config : { updateDoc : UnionMsg -> UnionDoc -> UnionDoc }
        config =
            { updateDoc = \\(UChild sub) d -> Tuple.first (Tea.update docRouter sub d) }

        viewUnionCheck : UnionDoc -> Html UnionMsg
        viewUnionCheck d =
            case d of
                OnlyDoc _ ->
                    Tea.viewUnion docRouter #onlyDoc (Html.text "ok")

        updatedPanel : Int
        updatedPanel =
            case router of
                Tea.Router (Tea.RouterBuilder b) ->
                    let
                        m0 =
                            { selected = Just "a", events = Dict.empty, panel = Panel.init "P" }

                        ( m1, _ ) =
                            Tea.update router (b.slots.panel.wrap Panel.Inc) m0
                    in
                    m1.panel.count

        updatedUnion : Int
        updatedUnion =
            case docRouter of
                Tea.Router (Tea.RouterBuilder b) ->
                    case config.updateDoc (UChild (b.slots.onlyDoc.wrap Helper.Bump)) (OnlyDoc { n = 41 }) of
                        OnlyDoc d ->
                            d.n
        """;

    TypeChecker.checkProject(Extensions.GENERICS, PANEL_SRC, helperSrc, appSrc);
    // Also verify duplicate entry module (as passed by `elm make --project ... App.elm`) elaborates cleanly.
    var elaborated =
        pl.matsuo.elm.generics.GenericElaborator.elaborateSources(
            java.util.List.of(PANEL_SRC, helperSrc, appSrc, appSrc), Extensions.GENERICS);
    assertEquals(
        1,
        elaborated.stream().filter(m -> m.name().equals("MixedApp")).count(),
        "duplicate module should be deduplicated");
    Project p = Project.load(Extensions.GENERICS, PANEL_SRC, helperSrc, appSrc);
    assertEquals(1L, p.value("MixedApp", "updatedPanel"));
    assertEquals(42L, p.value("MixedApp", "updatedUnion"));
  }
}
