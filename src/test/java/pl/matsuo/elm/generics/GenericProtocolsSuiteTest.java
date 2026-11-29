package pl.matsuo.elm.generics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.interp.Project;
import pl.matsuo.elm.types.TypeChecker;

/**
 * End-to-end tests for all extended generic protocols and library enhancements:
 * Default, Db.Generic, Kv.Codec, Form.Editor, Combine (Semigroup & Average),
 * Fuzz.Generic, Record (homogeneous table), Prism, Uniplate, Enum.Table & TagName,
 * Json.Codec/Builder wire extensions, and Tea (ComponentWithContext, listComponent,
 * union-model ExplicitRouter).
 */
class GenericProtocolsSuiteTest {

  @Test
  void defaultProtocolDerivesEmptyRecords() {
    String src =
        """
        module Main exposing (..)

        import Default
        import Dict exposing (Dict)
        import Set exposing (Set)

        type alias Meta =
            { count : Int
            , score : Float
            , name : String
            , active : Bool
            , note : Maybe String
            , tags : List String
            , ids : Set Int
            , extra : Dict String Int
            }

        empty : Meta
        empty =
            Default.value (derive Default.Default Meta)

        summary : ( Int, String, Bool, Int )
        summary =
            ( empty.count, empty.name, empty.active, List.length empty.tags + Set.size empty.ids + Dict.size empty.extra )
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("(0, , false, 0)", p.value("Main", "summary").toString());
  }

  @Test
  void dbGenericRowDecoderDerivesPositionalSqlDecoders() {
    String src =
        """
        module Main exposing (..)

        import Db
        import Db.Generic as DbG

        type alias UserRow =
            { id : Int
            , name : String
            , rating : Float
            , active : Bool
            , nickname : Maybe String
            }

        userRow : Db.RowDecoder UserRow
        userRow =
            DbG.toRowDecoder (derive DbG.RowDecoder UserRow)

        decoded : String
        decoded =
            case Db.decodeRow userRow [ Db.VInt 7, Db.VText "Ada", Db.VReal 9.5, Db.VBool True, Db.VNull ] of
                Ok u ->
                    String.fromInt u.id ++ ":" ++ u.name ++ ":" ++ Maybe.withDefault "none" u.nickname

                Err e ->
                    "ERR:" ++ e
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("7:Ada:none", p.value("Main", "decoded"));
  }

  @Test
  void kvCodecFormatsAndParsesWithBuilderOverrides() {
    String src =
        """
        module Main exposing (..)

        import Kv.Codec as Kv

        type alias Settings =
            { theme : String
            , fontSize : Int
            , compact : Bool
            , seed : String
            }

        codec : Kv.CodecOf Settings
        codec =
            derive Kv.CodecOf Settings
                |> Kv.toBuilder
                |> Kv.rename #fontSize "font-size"
                |> Kv.optional #compact False
                |> Kv.omit #seed "runtime"
                |> Kv.build

        formatted : String
        formatted =
            Kv.format codec { theme = "dark", fontSize = 14, compact = True, seed = "x" }

        parsed : String
        parsed =
            case Kv.parse codec "# comment\\ntheme = light\\nfont-size = 16\\n" of
                Ok s ->
                    s.theme ++ ":" ++ String.fromInt s.fontSize ++ ":" ++ s.seed

                Err e ->
                    "ERR:" ++ e
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("theme=dark\nfont-size=14\ncompact=true", p.value("Main", "formatted"));
    assertEquals("light:16:runtime", p.value("Main", "parsed"));
  }

  @Test
  void combineSemigroupAndAverageWorkOnRecords() {
    String src =
        """
        module Main exposing (..)

        import Combine

        type alias Style =
            { classes : List String
            , bold : Bool
            , color : Maybe String
            , size : Maybe Int
            }

        styleMerge : Combine.Semigroup Style
        styleMerge =
            derive Combine.Semigroup Style

        merged : Style
        merged =
            Combine.combine styleMerge
                { classes = [ "a" ], bold = False, color = Just "red", size = Just 12 }
                { classes = [ "b" ], bold = True, color = Nothing, size = Just 16 }

        mergedSummary : ( Int, Bool, String, Int )
        mergedSummary =
            ( List.length merged.classes
            , merged.bold
            , Maybe.withDefault "" merged.color
            , Maybe.withDefault 0 merged.size
            )

        type alias Snapshot =
            { wellbeing : Float
            , trust : Float
            , count : Int
            }

        snapAvg : Combine.Average Snapshot
        snapAvg =
            derive Combine.Average Snapshot

        avgSnap : Snapshot
        avgSnap =
            Combine.average snapAvg
                [ { wellbeing = 1.0, trust = 0.2, count = 10 }
                , { wellbeing = 3.0, trust = 0.8, count = 20 }
                ]

        avgSummary : ( Float, Float, Int )
        avgSummary =
            ( avgSnap.wellbeing, avgSnap.trust, avgSnap.count )
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("(2, true, red, 16)", p.value("Main", "mergedSummary").toString());
    assertEquals("(2.0, 0.5, 15)", p.value("Main", "avgSummary").toString());
  }

  @Test
  void jsonCodecWireExtensionsUnwrapNewtypeFlattenRecordFallbackKeyOmitNothingAndStringDict() {
    String src =
        """
        module Main exposing (..)

        import Dict exposing (Dict)
        import Json.Builder as JB
        import Json.Codec as JC
        import Json.Decode as D

        type Comment
            = Comment
                { id : Int
                , body : String
                , replies : List Comment
                }

        commentCodec : JC.Codec Comment
        commentCodec =
            JC.withUnionConfig (\\c -> { c | unwrapNewtype = True }) (derive JC.Codec Comment)

        type Control
            = Slider { min : Float, max : Float }
            | Checkbox

        controlCodec : JC.Codec Control
        controlCodec =
            JC.withUnionConfig
                (\\c -> { c | tagField = "t", flattenRecordPayload = True, renameTag = String.toLower })
                (derive JC.Codec Control)

        type alias Doc =
            { seq : Int
            , cached : Maybe String
            , counts : Dict String Int
            }

        docCodec : JC.CodecOf Doc
        docCodec =
            (derive JC.CodecOf Doc using [ JC.stringDict JC.int ])
                |> JB.toBuilder
                |> JB.fallbackKey #seq "nextId"
                |> JB.omitNothing #cached
                |> JB.build

        commentJson : String
        commentJson =
            JC.encodeString 0 commentCodec (Comment { id = 1, body = "hi", replies = [] })

        commentRoundTrip : Bool
        commentRoundTrip =
            JC.decodeString commentCodec commentJson == Ok (Comment { id = 1, body = "hi", replies = [] })

        sliderJson : String
        sliderJson =
            JC.encodeString 0 controlCodec (Slider { min = 0, max = 10 })

        sliderRoundTrip : Bool
        sliderRoundTrip =
            JC.decodeString controlCodec sliderJson == Ok (Slider { min = 0, max = 10 })

        docJsonNothing : String
        docJsonNothing =
            JB.encodeString 0 docCodec { seq = 3, cached = Nothing, counts = Dict.fromList [ ( "a", 1 ) ] }

        docLegacySeq : Int
        docLegacySeq =
            case JB.decodeString docCodec "{\\"nextId\\":42,\\"counts\\":{\\"k\\":5}}" of
                Ok d ->
                    d.seq + (Dict.get "k" d.counts |> Maybe.withDefault 0)

                Err _ ->
                    -1
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("{\"id\":1,\"body\":\"hi\",\"replies\":[]}", p.value("Main", "commentJson"));
    assertEquals(Boolean.TRUE, p.value("Main", "commentRoundTrip"));
    assertEquals("{\"t\":\"slider\",\"min\":0,\"max\":10}", p.value("Main", "sliderJson"));
    assertEquals(Boolean.TRUE, p.value("Main", "sliderRoundTrip"));
    assertEquals("{\"seq\":3,\"counts\":{\"a\":1}}", p.value("Main", "docJsonNothing"));
    assertEquals(47L, p.value("Main", "docLegacySeq"));
  }

  @Test
  void enumTableAndPayloadTagNameWork() {
    String src =
        """
        module Main exposing (..)

        import Enum

        type UnitKind
            = Worker
            | Soldier
            | Archer

        unitEnum : Enum.Enum UnitKind
        unitEnum =
            derive Enum.Enum UnitKind

        hpTable : Enum.Table UnitKind Int
        hpTable =
            Enum.table unitEnum
                (\\k ->
                    case k of
                        Worker -> 30
                        Soldier -> 60
                        Archer -> 45
                )

        updatedHp : Int
        updatedHp =
            hpTable |> Enum.set Archer 55 |> (\\t -> Enum.get t Archer + Enum.index unitEnum Archer)

        type Slide
            = Title String
            | Custom (Int -> String)
            | Blank

        slideTag : Enum.TagName Slide
        slideTag =
            derive Enum.TagName Slide

        tagResult : String
        tagResult =
            Enum.tagName slideTag (Custom String.fromInt)
                ++ ":"
                ++ String.fromInt (Enum.tagIndex slideTag Blank)
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals(57L, p.value("Main", "updatedHp"));
    assertEquals("Custom:2", p.value("Main", "tagResult"));
  }

  @Test
  void recordHomogeneousTableReflectsAndRejectsMixedRecords() {
    String okSrc =
        """
        module Main exposing (..)

        import Dict
        import Record

        type alias Palette =
            { bg : String
            , fg : String
            , accent : String
            }

        paletteTable : Record.Table Palette String
        paletteTable =
            derive Record.Table Palette

        p0 : Palette
        p0 =
            { bg = "#000", fg = "#fff", accent = "#0af" }

        pairs : String
        pairs =
            Record.toPairs paletteTable p0
                |> List.map (\\( k, v ) -> k ++ "=" ++ v)
                |> String.join ","

        updated : String
        updated =
            Record.fromDict paletteTable (Dict.fromList [ ( "accent", "#f00" ) ]) p0
                |> .accent
        """;

    TypeChecker.checkProject(Extensions.GENERICS, okSrc);
    Project p = Project.load(Extensions.GENERICS, okSrc);
    assertEquals("bg=#000,fg=#fff,accent=#0af", p.value("Main", "pairs"));
    assertEquals("#f00", p.value("Main", "updated"));

    String badSrc =
        """
        module Bad exposing (..)

        import Record

        type alias Mixed =
            { name : String, count : Int }

        bad =
            derive Record.Table Mixed
        """;
    assertThrows(ElmTypeError.class, () -> TypeChecker.checkProject(Extensions.GENERICS, badSrc));
  }

  @Test
  void prismAndUniplateTransformRecursiveAsts() {
    String src =
        """
        module Main exposing (..)

        import Prism exposing (Prism)
        import Uniplate

        type ItemKind
            = Consumable String
            | Equipment { name : String, damage : Int }

        equipPrism : Prism ItemKind { name : String, damage : Int }
        equipPrism =
            { preview = \\k -> case k of
                Equipment e -> Just e
                _ -> Nothing
            , review = Equipment
            }

        dmgOptic =
            Prism.composeField equipPrism #damage

        boostedDmg : Int
        boostedDmg =
            Equipment { name = "Sword", damage = 5 }
                |> dmgOptic.modify (\\d -> d + 3)
                |> dmgOptic.preview
                |> Maybe.withDefault 0

        type Expr
            = Lit Int
            | Add Expr Expr
            | Call String (List Expr)

        exprPlate : Uniplate.Plate Expr Expr
        exprPlate =
            derive Uniplate.Plate Expr

        ast : Expr
        ast =
            Add (Lit 1) (Call "f" [ Lit 2, Add (Lit 3) (Lit 4) ])

        doubledSum : Int
        doubledSum =
            ast
                |> Uniplate.transform exprPlate
                    (\\e ->
                        case e of
                            Lit n -> Lit (n * 2)
                            other -> other
                    )
                |> Uniplate.universe exprPlate
                |> List.filterMap
                    (\\e ->
                        case e of
                            Lit n -> Just n
                            _ -> Nothing
                    )
                |> List.sum

        folded : Expr
        folded =
            Uniplate.rewrite exprPlate
                (\\e ->
                    case e of
                        Add (Lit a) (Lit b) -> Just (Lit (a + b))
                        _ -> Nothing
                )
                (Add (Lit 10) (Add (Lit 20) (Lit 12)))

        foldedVal : Int
        foldedVal =
            case folded of
                Lit n -> n
                _ -> -1
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals(8L, p.value("Main", "boostedDmg"));
    assertEquals(20L, p.value("Main", "doubledSum"));
    assertEquals(42L, p.value("Main", "foldedVal"));
  }

  @Test
  void fuzzGenericAndFormEditorDeriveAndRun() {
    String src =
        """
        module Main exposing (..)

        import Form.Editor as FE
        import Fuzz.Generic as FG
        import Html exposing (Html)

        type alias Config =
            { title : String
            , count : Int
            , ratio : Float
            , enabled : Bool
            }

        configFuzzer =
            FG.toFuzzer (derive FG.Fuzzer Config)

        sampleValid : Bool
        sampleValid =
            let
                c = configFuzzer.gen 42
            in
            c.count == c.count && (c.enabled || not c.enabled)

        configEditor : FE.EditorOf Config
        configEditor =
            derive FE.EditorOf Config
                |> FE.toBuilder
                |> FE.label #title "Title"
                |> FE.intRange #count 1 10 1
                |> FE.range #ratio 0.0 1.0 0.1
                |> FE.build

        renderForm : Config -> Html Config
        renderForm =
            FE.view configEditor identity
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals(Boolean.TRUE, p.value("Main", "sampleValid"));
  }

  @Test
  void teaListComponentContextAndUnionExplicitRouterWork() {
    String src =
        """
        module Main exposing (..)

        import Tea

        type alias Counter =
            { n : Int }

        type CounterMsg
            = Inc
            | AddStep

        counterWithCtx : Tea.ComponentWithContext Int Counter CounterMsg
        counterWithCtx =
            { update =
                \\step msg c ->
                    case msg of
                        Inc -> ( { c | n = c.n + 1 }, Cmd.none )
                        AddStep -> ( { c | n = c.n + step }, Cmd.none )
            , subscriptions = \\_ _ -> Sub.none
            }

        instance Tea.Component Counter where
            type Msg = CounterMsg
            update = \\msg c -> counterWithCtx.update 1 msg c
            subscriptions = Tea.noSubs

        type alias AppModel =
            { step : Int
            , primary : Counter
            , items : List Counter
            , plainTags : List String
            }

        type AppMsg
            = Child (Tea.MsgOf AppModel)

        appRouter : Tea.RouterOf AppModel AppMsg
        appRouter =
            derive Tea.Router AppModel
                |> Tea.mount Child
                |> Tea.toBuilder
                |> Tea.withContext #primary .step counterWithCtx
                |> Tea.build

        appResult : ( Int, Int )
        appResult =
            case appRouter of
                Tea.Router (Tea.RouterBuilder b) ->
                    let
                        m0 = { step = 10, primary = { n = 0 }, items = [ { n = 1 }, { n = 2 } ], plainTags = [ "a" ] }
                        ( m1, _ ) = Tea.update appRouter (b.slots.primary.wrap AddStep) m0
                        ( m2, _ ) = Tea.update appRouter (b.slots.items.wrap ( 1, Inc )) m1
                    in
                    ( m2.primary.n, List.sum (List.map .n m2.items) )

        type Doc
            = DocA Counter
            | DocB Counter

        type DocMsg
            = MsgA CounterMsg
            | MsgB CounterMsg

        -- Explicit union router matching by variant name (`DocA` -> `DocA` / fallback unique type)
        type Doc2
            = Alpha Counter

        type Doc2Msg
            = CustomAlphaMsg CounterMsg

        doc2Router : Tea.ExplicitRouterOf Doc2 Doc2Msg
        doc2Router =
            derive Tea.ExplicitRouter ( Doc2, Doc2Msg )

        doc2Result : Int
        doc2Result =
            case Tea.tryUpdate doc2Router (CustomAlphaMsg Inc) (Alpha { n = 9 }) of
                Just ( Alpha c, _ ) -> c.n
                _ -> -1
        """;

    TypeChecker.checkProject(Extensions.GENERICS, src);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("(10, 4)", p.value("Main", "appResult").toString());
    assertEquals(10L, p.value("Main", "doc2Result"));
  }
}
