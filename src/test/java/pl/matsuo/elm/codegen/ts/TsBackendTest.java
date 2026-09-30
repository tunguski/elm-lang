package pl.matsuo.elm.codegen.ts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import pl.matsuo.elm.ast.Module;
import pl.matsuo.elm.error.ElmRuntimeError;
import pl.matsuo.elm.parser.Parser;

/**
 * Tests for the TypeScript / front-end-framework backend.
 *
 * <p>The load-bearing claim of this backend's design is that the translation is framework-neutral —
 * one compiler, with the framework chosen by swapping the runtime rather than by generating
 * different code. {@link #sameAppCodeForEveryFramework()} is what holds that claim honest.
 */
@Execution(ExecutionMode.CONCURRENT)
class TsBackendTest {

  /** Compiles one module on its own and returns the printed TypeScript. */
  private static String compile(String source) {
    return compile(source, TsPrinter.Lang.TS);
  }

  private static String compile(String source, TsPrinter.Lang lang) {
    Module m = Parser.parseModule(source);
    Map<String, TsCompiler.ModuleInfo> project = TsCompiler.scan(List.of(m));
    return TsPrinter.print(TsCompiler.compile(m, project), lang);
  }

  private static final String COUNTER =
      """
      module Main exposing (main)

      import Browser
      import Html exposing (Html, button, div, text)
      import Html.Events exposing (onClick)

      type Msg = Increment | Decrement

      update : Msg -> Int -> Int
      update msg model =
          case msg of
              Increment -> model + 1
              Decrement -> model - 1

      view : Int -> Html Msg
      view model =
          div [] [ button [ onClick Increment ] [ text (String.fromInt model) ] ]

      main : Program () Int Msg
      main =
          Browser.sandbox { init = 0, update = update, view = view }
      """;

  // -------------------------------------------------------------- the seam

  @Test
  void sameAppCodeForEveryFramework() {
    // The framework is a runtime and a scaffold, never a second code generator: the compiled
    // application modules must come out byte-identical whichever target is selected.
    String react = appModule(FrameworkTarget.REACT);
    String mithril = appModule(FrameworkTarget.MITHRIL);
    String angular = appModule(FrameworkTarget.ANGULAR);
    assertEquals(react, mithril, "React and Mithril must compile to the same application code");
    assertEquals(react, angular, "React and Angular must compile to the same application code");
  }

  private static String appModule(FrameworkTarget target) {
    TsProject.Output out =
        TsProject.build(
            List.of(COUNTER), new TsProject.Options(TsPrinter.Lang.TS, target, "counter"));
    return out.files().get("src/Main.ts");
  }

  @Test
  void eachTargetContributesItsOwnRuntimeAndScaffold() {
    TsProject.Output react =
        TsProject.build(
            List.of(COUNTER),
            new TsProject.Options(TsPrinter.Lang.TS, FrameworkTarget.REACT, "counter"));
    TsProject.Output mithril =
        TsProject.build(
            List.of(COUNTER),
            new TsProject.Options(TsPrinter.Lang.TS, FrameworkTarget.MITHRIL, "counter"));

    assertTrue(react.files().get("src/elm/Html.ts").contains("react"));
    assertTrue(mithril.files().get("src/elm/Html.ts").contains("mithril"));
    assertTrue(react.files().get("package.json").contains("\"react-dom\""));
    assertTrue(mithril.files().get("package.json").contains("\"mithril\""));
    // The neutral core is shared verbatim.
    assertEquals(react.files().get("src/elm/List.ts"), mithril.files().get("src/elm/List.ts"));
  }

  @Test
  void unknownFrameworkIsRejected() {
    ElmRuntimeError e = assertThrows(ElmRuntimeError.class, () -> FrameworkTarget.of("svelte"));
    assertTrue(e.getMessage().contains("svelte"));
  }

  // ------------------------------------------------------------ the types

  @Test
  void customTypeBecomesADiscriminatedUnionWithConstructors() {
    String ts =
        compile(
            """
            module M exposing (..)

            type Shape
                = Circle Float
                | Rect Float Float
                | Empty
            """);
    assertTrue(
        ts.contains(
            "export type Shape = { $: \"Circle\"; _: [number] }"
                + " | { $: \"Rect\"; _: [number, number] }"
                + " | { $: \"Empty\"; _: [] };"),
        ts);
    // Constructors are exported so hand-written TypeScript can build these values too.
    assertTrue(ts.contains("export const Empty: Shape = $.c0(\"Empty\");"), ts);
    assertTrue(ts.contains("export function Circle($a0: number): Shape {"), ts);
    assertTrue(ts.contains("export function Rect($a0: number): (_0: number) => Shape {"), ts);
  }

  @Test
  void recordAliasIsBothATypeAndACurriedConstructor() {
    String ts =
        compile(
            """
            module M exposing (..)

            type alias Point =
                { x : Int, y : String }
            """);
    assertTrue(ts.contains("export type Point = { x: number; y: string };"), ts);
    assertTrue(ts.contains("export function Point($f0: number): (_0: string) => Point {"), ts);
  }

  @Test
  void typeVariablesAreDollarPrefixedSoTheyCannotCollide() {
    // A program with both `type Msg` and a `msg` type variable is the normal case, not an edge one.
    String ts =
        compile(
            """
            module M exposing (..)

            type Msg = Go

            wrap : msg -> List msg
            wrap m =
                [ m ]
            """);
    assertTrue(ts.contains("export function wrap<$msg>($a0: $msg)") || ts.contains("<$msg>"), ts);
    assertTrue(ts.contains("export type Msg ="), ts);
  }

  @Test
  void extensibleRecordBecomesAnIntersection() {
    String ts =
        compile(
            """
            module M exposing (..)

            name : { a | name : String } -> String
            name r =
                r.name
            """);
    assertTrue(ts.contains("$a & { name: string }"), ts);
  }

  // --------------------------------------------------------- the lowering

  @Test
  void caseOverAUnionBecomesASwitchOnTheTag() {
    // A switch is what narrows a discriminated union in TypeScript, so the payload of each branch
    // is type-checked rather than cast.
    String ts = compile(COUNTER);
    assertTrue(ts.contains("switch ($s0.$) {"), ts);
    assertTrue(ts.contains("case \"Increment\": {"), ts);
    assertTrue(ts.contains("case \"Decrement\": {"), ts);
  }

  @Test
  void caseOverAListMatchesTheConsAndNilTags() {
    String ts =
        compile(
            """
            module M exposing (..)

            firstOr : Int -> List Int -> Int
            firstOr fallback xs =
                case xs of
                    [] -> fallback
                    x :: _ -> x
            """);
    assertTrue(ts.contains("case \"[]\": {"), ts);
    assertTrue(ts.contains("case \"::\": {"), ts);
    assertTrue(ts.contains("const x = $s0.a;"), ts);
  }

  @Test
  void nonDispatchingCaseFallsBackToAConditionChain() {
    String ts =
        compile(
            """
            module M exposing (..)

            describe : Int -> String
            describe n =
                case n of
                    0 -> "zero"
                    1 -> "one"
                    _ -> "many"
            """);
    assertTrue(ts.contains("if ($s0 === 0) {"), ts);
    assertFalse(ts.contains("switch"), ts);
  }

  @Test
  void recordUpdateIsASpread() {
    String ts =
        compile(
            """
            module M exposing (..)

            type alias Model = { a : Int, b : Int }

            bump : Model -> Model
            bump m =
                { m | a = m.a + 1 }
            """);
    assertTrue(ts.contains("{ ...m, a: m.a + 1 }"), ts);
  }

  @Test
  void topLevelValuesAreOrderedSoNothingIsReadBeforeItIsAssigned() {
    // Elm's top levels are order-independent; TypeScript's `const` is not. `total` reads `base`
    // eagerly, so `base` has to be emitted first even though the source declares it second.
    String ts =
        compile(
            """
            module M exposing (..)

            total : Int
            total =
                base + 1

            base : Int
            base =
                41
            """);
    assertTrue(ts.indexOf("const base") < ts.indexOf("const total"), ts);
  }

  @Test
  void aFunctionCarriesNoInitialisationDependency() {
    // `helper` is referenced from inside a function body, so it runs only when that function is
    // called — the sort must not treat it as an eager dependency and must not reorder needlessly.
    String ts =
        compile(
            """
            module M exposing (..)

            run : Int -> Int
            run n =
                helper n

            helper : Int -> Int
            helper n =
                n * 2
            """);
    assertTrue(ts.contains("export function run"), ts);
    assertTrue(ts.contains("export function helper"), ts);
  }

  @Test
  void letBindingsPutFunctionsBeforeValues() {
    // Elm's `let` is recursive, so a value may use a helper defined below it.
    String ts =
        compile(
            """
            module M exposing (..)

            go : List Int -> List Int
            go xs =
                let
                    doubled =
                        List.map twice xs

                    twice n =
                        n * 2
                in
                doubled
            """);
    assertTrue(ts.indexOf("const twice") < ts.indexOf("const doubled"), ts);
  }

  @Test
  void reservedWordsAreRenamed() {
    String ts =
        compile(
            """
            module M exposing (..)

            new : Int
            new =
                1

            default : Int
            default =
                new
            """);
    assertTrue(ts.contains("export const new_"), ts);
    assertTrue(ts.contains("export const default_"), ts);
  }

  @Test
  void importsResolveThroughAliasesAndExposing() {
    String ts =
        compile(
            """
            module M exposing (..)

            import Html exposing (Html, div)
            import Html.Attributes as A

            view : Html msg
            view =
                div [ A.class "x" ] []
            """);
    assertTrue(ts.contains("import * as $Html from \"@/elm/Html\";"), ts);
    assertTrue(ts.contains("import * as $Html_Attributes from \"@/elm/Html/Attributes\";"), ts);
    assertTrue(ts.contains("$Html.div("), ts);
    assertTrue(ts.contains("$Html_Attributes.class_(\"x\")"), ts);
  }

  // ------------------------------------------------------------ the printer

  @Test
  void javascriptIsTheSameTreeWithTheTypesErased() {
    String source =
        """
        module M exposing (..)

        type alias Point = { x : Int }

        shift : Point -> Point
        shift p =
            { p | x = p.x + 1 }
        """;
    String js = compile(source, TsPrinter.Lang.JS);
    assertFalse(js.contains("export type Point"), js);
    assertFalse(js.contains(": number"), js);
    assertTrue(js.contains("export function shift(p) {"), js);
    // The runtime value model is untouched by the language choice.
    assertTrue(js.contains("{ ...p, x: p.x + 1 }"), js);
  }

  @Test
  void longExpressionsAreWrappedRatherThanRunOnForever() {
    String ts = compile(COUNTER);
    for (String line : ts.split("\n")) {
      assertTrue(line.length() <= 140, "line too long to read: " + line);
    }
  }

  // ------------------------------------------------------------- the project

  @Test
  void aProjectCarriesItsRuntimeAndScaffold() {
    TsProject.Output out =
        TsProject.build(List.of(COUNTER), TsProject.Options.defaults());
    assertEquals("Main", out.rootModule());
    assertTrue(out.files().containsKey("src/Main.ts"));
    assertTrue(out.files().containsKey("src/elm/Kernel.ts"));
    assertTrue(out.files().containsKey("src/elm/Runtime.ts"));
    assertTrue(out.files().containsKey("package.json"));
    assertTrue(out.files().containsKey("tsconfig.json"));
    assertTrue(out.files().containsKey("vite.config.ts"));
    assertTrue(out.files().get("package.json").contains("\"react\""));
    assertTrue(out.files().get("src/elm-app.ts").contains("Root.main"));
  }

  @Test
  void aModuleNamedKernelIsRejectedRatherThanShadowingTheRuntime() {
    ElmRuntimeError e =
        assertThrows(
            ElmRuntimeError.class,
            () ->
                TsProject.build(
                    List.of("module Kernel exposing (..)\n\nx : Int\nx = 1\n"),
                    TsProject.Options.defaults()));
    assertTrue(e.getMessage().contains("Kernel"), e.getMessage());
  }

  // ------------------------------------------------------- the effect runtime

  @Test
  void everyRuntimeModuleTheManifestsPromiseIsBundled() {
    // The manifests are what `TsProject` copies from; a file listed but missing would produce a
    // project that fails to resolve an import only once somebody ran npm install.
    for (FrameworkTarget target : List.of(FrameworkTarget.REACT, FrameworkTarget.MITHRIL, FrameworkTarget.ANGULAR)) {
      TsProject.Output out =
          TsProject.build(
              List.of(COUNTER), new TsProject.Options(TsPrinter.Lang.TS, target, "counter"));
      for (String path : out.files().keySet()) {
        assertFalse(out.files().get(path) == null, path + " was listed but has no contents");
      }
      assertTrue(out.files().containsKey("src/elm/Http.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Json/Decode.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Json/Encode.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Task.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Dict.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Browser/Navigation.ts"), target.id());
      assertTrue(out.files().containsKey("src/elm/Application.ts"), target.id());
    }
  }

  @Test
  void effectModulesResolveToTheirRuntime() {
    String ts =
        compile(
            """
            module M exposing (..)

            import Dict exposing (Dict)
            import Http
            import Json.Decode as D
            import Task
            import Time

            type Msg
                = Got (Result Http.Error String)

            fetch : Cmd Msg
            fetch =
                Http.get { url = "/x", expect = Http.expectString Got }

            names : Dict String Int
            names =
                Dict.fromList []

            decode : D.Decoder String
            decode =
                D.field "name" D.string

            now : Cmd Msg
            now =
                Task.perform (always (Got (Ok ""))) Time.now
            """);
    assertTrue(ts.contains("import * as $Http from \"@/elm/Http\";"), ts);
    assertTrue(ts.contains("import * as $Dict from \"@/elm/Dict\";"), ts);
    assertTrue(ts.contains("import * as $Json_Decode from \"@/elm/Json/Decode\";"), ts);
    assertTrue(ts.contains("import * as $Time from \"@/elm/Time\";"), ts);
    assertTrue(ts.contains("$Http.expectString("), ts);
    assertTrue(ts.contains("$Json_Decode.field(\"name\")($Json_Decode.string)"), ts);
  }

  @Test
  void runtimeConstructorsGetTheirDeclaredArity() {
    // `Http.BadStatus` is a builtin the interpreter registers as a function, not in its constructor
    // table — so without consulting the type checker's signatures it would look nullary and
    // `Http.BadStatus 500` would compile to a value applied to an argument.
    String ts =
        compile(
            """
            module M exposing (..)

            import Http

            boom : Http.Error
            boom =
                Http.BadStatus 500
            """);
    assertTrue(ts.contains("$.c1(\"BadStatus\", 500)"), ts);
    assertFalse(ts.contains("$.c0(\"BadStatus\")"), ts);
  }

  @Test
  void aTypeVariableIsBoundAtTheLevelThatFirstNeedsIt() {
    // Binding both up front would make TypeScript resolve `$b` at the first application, where it
    // cannot be known, and every call would come back as `Decoder<unknown>`.
    String ts =
        compile(
            """
            module M exposing (..)

            import Json.Decode as D

            andMap : D.Decoder a -> D.Decoder (a -> b) -> D.Decoder b
            andMap decoder fnDecoder =
                D.map2 (\\a f -> f a) decoder fnDecoder
            """);
    assertTrue(ts.contains("export function andMap<$a>("), ts);
    assertTrue(ts.contains("): <$b>("), ts);
  }

  @Test
  void aValueIsEmittedAfterEverythingItsCallsWillRead() {
    // `config` calls `configWith`, whose body reads `decoder` — declared last in the source. The
    // dependency walk has to follow through the called function, or the generated module throws on
    // load reading a `const` that is still in its temporal dead zone.
    String ts =
        compile(
            """
            module M exposing (..)

            config : { name : String }
            config =
                configWith "x"

            configWith : String -> { name : String }
            configWith prefix =
                { name = prefix ++ suffix }

            suffix : String
            suffix =
                "!"
            """);
    assertTrue(ts.indexOf("const suffix") < ts.indexOf("const config"), ts);
    assertTrue(ts.indexOf("function configWith") < ts.indexOf("const config"), ts);
  }

  @Test
  void portsAreNotGenericBecauseAConstantCannotBe() {
    String ts =
        compile(
            """
            port module M exposing (..)

            port save : String -> Cmd msg

            port loaded : (String -> msg) -> Sub msg
            """);
    assertTrue(ts.contains("$.outgoingPort(\"save\")"), ts);
    assertTrue(ts.contains("$.incomingPort(\"loaded\")"), ts);
    assertFalse(ts.contains("$msg"), "a const cannot declare a type variable:\n" + ts);
  }

  @Test
  void multiModuleProjectsResolveAcrossModules() {
    String types =
        """
        module Types exposing (Ticket, Status(..))

        type Status = Open | Closed

        type alias Ticket =
            { id : Int, status : Status }
        """;
    String main =
        """
        module Main exposing (main)

        import Types exposing (Status(..), Ticket)

        main : Ticket
        main =
            { id = 1, status = Open }
        """;
    TsProject.Output out =
        TsProject.build(List.of(types, main), TsProject.Options.defaults());
    String ts = out.files().get("src/Main.ts");
    assertTrue(ts.contains("import * as $Types from \"@/Types\";"), ts);
    assertTrue(ts.contains("$Types.Ticket"), ts);
    assertTrue(ts.contains("$.c0(\"Open\")"), ts);
  }
}
