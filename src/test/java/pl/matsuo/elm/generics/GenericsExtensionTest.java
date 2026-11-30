package pl.matsuo.elm.generics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pl.matsuo.elm.bytecode.BytecodeInterpreter;
import pl.matsuo.elm.codegen.js.JsCompiler;
import pl.matsuo.elm.codegen.ts.FrameworkTarget;
import pl.matsuo.elm.codegen.ts.TsPrinter;
import pl.matsuo.elm.codegen.ts.TsProject;
import pl.matsuo.elm.codegen.wasm.WasmCompiler;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.error.ElmSyntaxError;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.fmt.Formatter;
import pl.matsuo.elm.interp.Interpreter;
import pl.matsuo.elm.interp.Project;
import pl.matsuo.elm.interp.Show;
import pl.matsuo.elm.parser.Parser;
import pl.matsuo.elm.pkg.ElmJson;
import pl.matsuo.elm.types.TypeChecker;

/**
 * Core tests for {@code --ext=generics}: flag gating, {@code #field} lenses, {@code Fields f r},
 * {@code Field.Table}, {@code Json.SetterMap}, custom user protocols ({@code Enum}, restricted
 * flat-record protocols), {@code elm expand}, formatting, and cross-backend compilation.
 */
class GenericsExtensionTest {

  @Test
  void syntaxIsRejectedWithoutFlagAndStockElmStillWorks() {
    String withLens = "module M exposing (..)\nf r = #age.get r\n";
    ElmSyntaxError err = assertThrows(ElmSyntaxError.class, () -> Parser.parseModule(withLens));
    assertTrue(err.getMessage().contains("--ext=generics"), err.getMessage());

    String withProto = "module M exposing (..)\nprotocol Foo a where\n    x = 1\n";
    assertThrows(ElmSyntaxError.class, () -> Parser.parseModule(withProto));

    // In stock Elm mode, identifiers named `derive`, `protocol`, `instance` stay ordinary variables!
    String stockElm =
        """
        module Stock exposing (..)

        protocol = 10
        instance = 20
        derive x = x + 1
        main = derive (protocol + instance)
        """;
    assertEquals(31L, Interpreter.load(stockElm).value("main"));
    assertNotNull(TypeChecker.checkModule(stockElm));
  }

  @Test
  void elmJsonParsesExtensionsField() {
    String json =
        """
        {
            "type": "application",
            "elm-version": "0.19.1",
            "extensions": ["generics"],
            "source-directories": ["src"],
            "dependencies": { "direct": {}, "indirect": {} },
            "test-dependencies": { "direct": {}, "indirect": {} }
        }
        """;
    ElmJson parsed = ElmJson.parse(json);
    assertTrue(parsed.extensions().generics());
    assertTrue(parsed.render().contains("\"extensions\""));
  }

  @Test
  void fieldLensWorksAcrossTruffleBytecodeJsTsAndWasm() {
    String src =
        """
        module LensDemo exposing (..)

        import Field

        type alias User =
            { name : String
            , age : Int
            }

        bumpAge : User -> User
        bumpAge u =
            Field.modify #age (\\a -> a + 1) u

        main : Int
        main =
            (bumpAge { name = "Ada", age = 36 }).age

        fieldName : String
        fieldName =
            #age.name
        """;

    TypeChecker.checkModule(src, Extensions.GENERICS);

    // 1. Truffle interpreter
    Project proj = Project.load(Extensions.GENERICS, src);
    assertEquals(37L, proj.value("LensDemo", "main"));
    assertEquals("age", proj.value("LensDemo", "fieldName"));

    // 2. Bytecode VM
    assertEquals(37L, BytecodeInterpreter.load(src, Extensions.GENERICS).value("main"));

    // 3. JavaScript backend
    String js = JsCompiler.moduleProgram(src, Extensions.GENERICS);
    assertTrue(js.contains("bumpAge"));

    // 4. TypeScript backend
    TsProject.Output ts =
        TsProject.build(
            List.of(src),
            new TsProject.Options(
                TsPrinter.Lang.TS, FrameworkTarget.REACT, "lens-demo", null, Extensions.GENERICS));
    assertTrue(ts.files().containsKey("src/LensDemo.ts"));

    // 5. Linear WASM backend (pure numeric snippet using #x lens)
    String wasmSrc =
        """
        module WasmLens exposing (..)

        incX : { x : Int, y : Int } -> Int
        incX r =
            (#x.set (r.x + 10) r).x

        main : Int
        main =
            incX { x = 5, y = 2 }
        """;
    byte[] wasm = WasmCompiler.moduleFromSource(wasmSrc, Extensions.GENERICS);
    assertTrue(wasm.length > 8);
  }

  @Test
  void staticallyTypedFieldTableAndVariantAccessors() {
    String src =
        """
        module TableDemo exposing (..)

        import Field exposing (Field, Setter, Variant)

        type alias User =
            { id : Int
            , name : String
            , active : Bool
            }

        userFields : Fields Field User
        userFields =
            derive Field.Table User

        initial : User
        initial =
            { id = 1, name = "Ada", active = False }

        updatedViaTable : User
        updatedViaTable =
            initial
                |> userFields.name.set "Grace"
                |> userFields.active.set True

        type Account
            = Guest
            | Member User

        memberVariant : Variant Account User
        memberVariant =
            { preview = \\a -> case a of
                Member u -> Just u
                Guest -> Nothing
            , review = Member
            }

        memberName =
            Field.variantField memberVariant #name

        renamedMember : String
        renamedMember =
            Member initial
                |> memberName.set "Linus"
                |> memberName.preview
                |> Maybe.withDefault ""

        guestUnchanged : Bool
        guestUnchanged =
            Field.isVariant memberVariant (memberName.set "Nobody" Guest)
        """;

    TypeChecker.checkModule(src, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, src);

    assertEquals(
        "{ id = 1, name = \"Grace\", active = True }",
        Show.plain(p.value("TableDemo", "updatedViaTable")));
    assertEquals("Linus", p.value("TableDemo", "renamedMember"));
    assertEquals(Boolean.FALSE, p.value("TableDemo", "guestUnchanged"));
  }

  @Test
  void fieldTableCatchesTypeErrorsAtCompileTime() {
    String badSetterType =
        """
        module BadSetter exposing (..)

        import Field exposing (Field)

        type alias User = { id : Int, name : String }

        userFields : Fields Field User
        userFields =
            derive Field.Table User

        oops : User -> User
        oops u =
            userFields.id.set "not-an-int" u
        """;
    assertThrows(ElmTypeError.class, () -> TypeChecker.checkModule(badSetterType, Extensions.GENERICS));

    String badFieldName =
        """
        module BadField exposing (..)

        import Field exposing (Field)

        type alias User = { id : Int, name : String }

        userFields : Fields Field User
        userFields =
            derive Field.Table User

        oops u =
            userFields.nam.get u
        """;
    ElmTypeError err =
        assertThrows(
            ElmTypeError.class, () -> TypeChecker.checkModule(badFieldName, Extensions.GENERICS));
    assertTrue(err.getMessage().contains("name"), err.getMessage());
  }

  @Test
  void restrictedProtocolEnumWorksForNullaryUnionsAndRejectsPayloadsAndRecords() {
    String ok =
        """
        module EnumOk exposing (..)

        import Enum

        type Color
            = Red
            | Green
            | Blue

        colorEnum : Enum.Enum Color
        colorEnum =
            derive Enum.Enum Color

        allNames : List String
        allNames =
            List.map (Enum.toString colorEnum) (Enum.all colorEnum)

        parsed : Maybe Color
        parsed =
            Enum.fromString colorEnum "Green"

        missing : Maybe Color
        missing =
            Enum.fromString colorEnum "Yellow"
        """;
    TypeChecker.checkModule(ok, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, ok);
    assertEquals("[\"Red\",\"Green\",\"Blue\"]", Show.plain(p.value("EnumOk", "allNames")));
    assertEquals("Just Green", Show.plain(p.value("EnumOk", "parsed")));
    assertEquals("Nothing", Show.plain(p.value("EnumOk", "missing")));

    // Custom type with a payload variant must be rejected at compile time!
    String badUnion =
        """
        module EnumBad exposing (..)

        import Enum

        type Shape = Circle Float | Point

        shapeEnum =
            derive Enum.Enum Shape
        """;
    ElmTypeError unionErr =
        assertThrows(ElmTypeError.class, () -> TypeChecker.checkModule(badUnion, Extensions.GENERICS));
    assertTrue(unionErr.getMessage().contains("Circle"), unionErr.getMessage());

    // Record must also be rejected by Enum at compile time!
    String badRec =
        """
        module EnumBadRec exposing (..)

        import Enum

        type alias Pt = { x : Int, y : Int }

        ptEnum =
            derive Enum.Enum Pt
        """;
    ElmTypeError recErr =
        assertThrows(ElmTypeError.class, () -> TypeChecker.checkModule(badRec, Extensions.GENERICS));
    assertTrue(recErr.getMessage().contains("does not support records"), recErr.getMessage());
  }

  @Test
  void userDefinedProtocolAndNonTeaInstanceAreRejected() {
    String userProtocol =
        """
        module CustomShow exposing (..)

        protocol Show a where
            kind = leaf
        """;

    ElmTypeError protoErr =
        assertThrows(
            ElmTypeError.class, () -> TypeChecker.checkModule(userProtocol, Extensions.GENERICS));
    assertTrue(
        protoErr.getMessage().contains("internal to the standard library"), protoErr.getMessage());

    String userInstance =
        """
        module CustomDefault exposing (..)

        import Default

        type Align = Left | Right

        instance Default.Default Align = Default.custom Left
        """;

    ElmTypeError instErr =
        assertThrows(
            ElmTypeError.class, () -> TypeChecker.checkProject(Extensions.GENERICS, userInstance));
    assertTrue(
        instErr.getMessage().contains("only allowed for `Tea.Component`"), instErr.getMessage());
    assertTrue(instErr.getMessage().contains("using [ ... ]"), instErr.getMessage());

    // Local `using [...]` override works cleanly without global `instance` declarations!
    String localUsing =
        """
        module LocalOverride exposing (..)

        import Default

        type Align = Left | Right

        type alias Box = { align : Align, label : String }

        emptyBox : Box
        emptyBox =
            Default.value (derive Default.Default Box using [ Default.custom Left ])

        isLeft : Bool
        isLeft =
            emptyBox.align == Left && emptyBox.label == ""
        """;

    TypeChecker.checkProject(Extensions.GENERICS, localUsing);
    Project p = Project.load(Extensions.GENERICS, localUsing);
    assertEquals(Boolean.TRUE, p.value("LocalOverride", "isLeft"));
  }

  @Test
  void expandProducesValidStandardElmAndFormatterHandlesNewSyntax() {
    String src =
        """
        module ExpandMe exposing (..)

        import Field exposing (Field)

        type alias Pt =
            { x : Int
            , y : Int
            }

        ptFields : Fields Field Pt
        ptFields =
            derive Field.Table Pt

        moved : Pt
        moved =
            #x.set 10 { x = 1, y = 2 }
        """;

    // Formatting preserves extension syntax cleanly.
    String formatted = Formatter.format(src, Extensions.GENERICS);
    assertTrue(formatted.contains("derive Field.Table Pt"));
    assertTrue(formatted.contains("#x.set"));

    // Expanding lowers everything into valid stock Elm (parsable with Extensions.STANDARD!).
    String expanded = GenericElaborator.expandToSource(src, List.of(), Extensions.GENERICS);
    assertFalse(expanded.contains("derive "));
    assertFalse(expanded.contains("#x"));
    assertNotNull(Parser.parseModule(expanded, Extensions.STANDARD));
  }

  @Test
  void cliCheckRunAndExpandWorkWithExtGenerics(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
      throws Exception {
    java.nio.file.Path file = dir.resolve("Main.elm");
    java.nio.file.Files.writeString(
        file,
        """
        module Main exposing (main)

        import Json.Builder as JB
        import Json.Codec as JC

        type alias User = { name : String, age : Int }

        codec : JC.CodecOf User
        codec =
            derive JC.CodecOf User
                |> JB.toBuilder
                |> JB.rename #name "user_name"
                |> JB.build

        main : String
        main =
            JB.encodeString 0 codec { name = "Ada", age = 36 }
        """);

    assertEquals(0, pl.matsuo.elm.Main.run("check", file.toString(), "--ext=generics"));
    assertEquals(0, pl.matsuo.elm.Main.run("run", file.toString(), "--ext=generics"));
    assertEquals(0, pl.matsuo.elm.Main.run("expand", file.toString(), "--ext=generics"));
    // Without --ext=generics, syntax must be rejected with non-zero exit code!
    assertNotEquals(0, pl.matsuo.elm.Main.run("check", file.toString()));
  }
}
