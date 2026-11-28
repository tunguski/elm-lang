package pl.matsuo.elm.generics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import pl.matsuo.elm.codegen.ts.FrameworkTarget;
import pl.matsuo.elm.codegen.ts.TsPrinter;
import pl.matsuo.elm.codegen.ts.TsProject;
import pl.matsuo.elm.config.Extensions;
import pl.matsuo.elm.error.ElmTypeError;
import pl.matsuo.elm.interp.Project;
import pl.matsuo.elm.interp.Show;
import pl.matsuo.elm.types.TypeChecker;

/**
 * Tests for generic JSON serialization/deserialization ({@code Json.Codec}, {@code Json.CodecOf},
 * {@code Json.EncoderOf}, {@code Json.DecoderOf}) and statically typed builder customization
 * ({@code Json.Builder}).
 */
class JsonGenericCodecTest {

  @Test
  void defaultGenericJsonRoundTripsRecordsNestedTypesAndUnions() {
    String src =
        """
        module JsonRoundTrip exposing (..)

        import Json.Builder as JB
        import Json.Codec as JC
        import Json.Decode as D

        type alias Address =
            { city : String
            , zip : String
            }

        type Role
            = Guest
            | Member Int
            | Admin String Bool

        type alias User =
            { id : Int
            , name : String
            , score : Float
            , active : Bool
            , tags : List String
            , nick : Maybe String
            , role : Role
            , address : Address
            }

        userCodec : JC.CodecOf User
        userCodec =
            derive JC.CodecOf User

        sample : User
        sample =
            { id = 42
            , name = "Ada"
            , score = 9.5
            , active = True
            , tags = [ "math", "code" ]
            , nick = Just "lovelace"
            , role = Member 7
            , address = { city = "London", zip = "SW1" }
            }

        encoded : String
        encoded =
            JB.encodeString 0 userCodec sample

        roundTripped : Result D.Error User
        roundTripped =
            JB.decodeString userCodec encoded

        matchesOriginal : Bool
        matchesOriginal =
            roundTripped == Ok sample
        """;

    TypeChecker.checkModule(src, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, src);
    String json = (String) p.value("JsonRoundTrip", "encoded");
    assertTrue(json.contains("\"name\":\"Ada\""), json);
    assertTrue(json.contains("\"$tag\":\"Member\""), json);
    assertTrue(json.contains("\"city\":\"London\""), json);
    assertEquals(Boolean.TRUE, p.value("JsonRoundTrip", "matchesOriginal"));
  }

  @Test
  void builderCustomizesGettersSettersKeysCodecsOmitOptionalAndExtras() {
    String src =
        """
        module JsonBuilderDemo exposing (..)

        import Json.Builder as JB
        import Json.Codec as JC
        import Json.Decode as D
        import Json.Encode as E

        type alias User =
            { id : Int
            , name : String
            , age : Int
            , role : String
            }

        defaultCodec : JC.CodecOf User
        defaultCodec =
            derive JC.CodecOf User

        stringIntCodec : JC.Codec Int
        stringIntCodec =
            JC.string
                |> JC.andThenMap
                    String.fromInt
                    (\\s ->
                        case String.toInt s of
                            Just n -> Ok n
                            Nothing -> Err ("bad int: " ++ s)
                    )

        customCodec : JC.CodecOf User
        customCodec =
            defaultCodec
                |> JB.toBuilder
                |> JB.rename #name "full_name"
                |> JB.withGetter #name (\\u -> String.toUpper u.name)
                |> JB.withSetter #name (\\v u -> { u | name = String.trim v })
                |> JB.withCodec #age stringIntCodec
                |> JB.omit #role "guest"
                |> JB.extraEncode "greeting" (\\u -> E.string ("Hi " ++ u.name))
                |> JB.extraDecode "bonusId" D.int (\\b u -> { u | id = u.id + b })
                |> JB.build

        -- Composable: derive a second layer from customCodec by re-including #role!
        adminCodec : JC.CodecOf User
        adminCodec =
            customCodec
                |> JB.toBuilder
                |> JB.include #role
                |> JB.optional #role "member"
                |> JB.build

        encodedCustom : String
        encodedCustom =
            JB.encodeString 0 customCodec { id = 1, name = "Ada", age = 36, role = "admin" }

        decodedCustom : Result D.Error User
        decodedCustom =
            JB.decodeString customCodec "{\\"id\\":1,\\"full_name\\":\\"  Ada  \\",\\"age\\":\\"36\\",\\"bonusId\\":10}"

        decodedAdminMissingRole : Result D.Error User
        decodedAdminMissingRole =
            JB.decodeString adminCodec "{\\"id\\":2,\\"full_name\\":\\" Grace \\",\\"age\\":\\"40\\"}"
        """;

    TypeChecker.checkModule(src, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, src);

    String encoded = (String) p.value("JsonBuilderDemo", "encodedCustom");
    assertTrue(encoded.contains("\"full_name\":\"ADA\""), encoded);
    assertTrue(encoded.contains("\"age\":\"36\""), encoded);
    assertTrue(encoded.contains("\"greeting\":\"Hi Ada\""), encoded);
    assertFalse(encoded.contains("\"role\""), "role should be omitted: " + encoded);

    assertEquals(
        "Ok { id = 11, name = \"Ada\", age = 36, role = \"guest\" }",
        Show.plain(p.value("JsonBuilderDemo", "decodedCustom")));
    assertEquals(
        "Ok { id = 2, name = \"Grace\", age = 40, role = \"member\" }",
        Show.plain(p.value("JsonBuilderDemo", "decodedAdminMissingRole")));
  }

  @Test
  void recursiveTypePolymorphicUsingAndUnionConfigCustomization() {
    String src =
        """
        module JsonAdvanced exposing (..)

        import Json.Codec as JC
        import Json.Decode as D

        type Tree a
            = Leaf a
            | Node (Tree a) (Tree a)

        type alias Page a =
            { items : List a
            , total : Int
            }

        -- Polymorphic container codec via `using [ itemCodec ]`!
        pageCodec : JC.Codec a -> JC.Codec (Page a)
        pageCodec itemCodec =
            derive JC.Codec (Page a) using [ itemCodec ]

        treeCodec : JC.Codec (Tree Int)
        treeCodec =
            derive JC.Codec (Tree Int)

        sampleTree : Tree Int
        sampleTree =
            Node (Leaf 1) (Node (Leaf 2) (Leaf 3))

        treeRoundTrip : Bool
        treeRoundTrip =
            JC.decodeString treeCodec (JC.encodeString 0 treeCodec sampleTree) == Ok sampleTree

        pageRoundTrip : Bool
        pageRoundTrip =
            let
                c = pageCodec JC.string
                pg = { items = [ "a", "b" ], total = 2 }
            in
            JC.decodeString c (JC.encodeString 0 c pg) == Ok pg

        -- Custom UnionConfig: custom tag key & nullary variants as plain JSON strings
        type Status = Pending | Active Int

        customStatusCodec : JC.Codec Status
        customStatusCodec =
            derive JC.Codec Status
                |> JC.withUnionConfig
                    (\\cfg ->
                        { cfg
                            | tagField = "type"
                            , argsField = "payload"
                            , nullaryAsString = True
                            , renameTag = String.toLower
                        }
                    )

        pendingJson : String
        pendingJson =
            JC.encodeString 0 customStatusCodec Pending

        activeJson : String
        activeJson =
            JC.encodeString 0 customStatusCodec (Active 5)

        statusRoundTrip : Bool
        statusRoundTrip =
            (JC.decodeString customStatusCodec pendingJson == Ok Pending)
                && (JC.decodeString customStatusCodec activeJson == Ok (Active 5))
        """;

    TypeChecker.checkModule(src, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals(Boolean.TRUE, p.value("JsonAdvanced", "treeRoundTrip"));
    assertEquals(Boolean.TRUE, p.value("JsonAdvanced", "pageRoundTrip"));
    assertEquals("\"pending\"", p.value("JsonAdvanced", "pendingJson"));
    assertEquals("{\"type\":\"active\",\"payload\":[5]}", p.value("JsonAdvanced", "activeJson"));
    assertEquals(Boolean.TRUE, p.value("JsonAdvanced", "statusRoundTrip"));
  }

  @Test
  void standaloneEncoderOfAndDecoderOfWorkAndBuilderChecksFieldTypes() {
    String src =
        """
        module OneWayJson exposing (..)

        import Json.Codec as JC
        import Json.Decode as D
        import Json.Encode as E

        type alias Point = { x : Int, y : Int }

        enc : JC.EncoderOf Point
        enc =
            derive JC.EncoderOf Point

        dec : JC.DecoderOf Point
        dec =
            derive JC.DecoderOf Point

        out : String
        out =
            E.encode 0 (JC.runRecordEncoder enc { x = 3, y = 4 })

        parsed : Result D.Error Point
        parsed =
            D.decodeString (JC.runRecordDecoder dec) out
        """;
    TypeChecker.checkModule(src, Extensions.GENERICS);
    Project p = Project.load(Extensions.GENERICS, src);
    assertEquals("{\"x\":3,\"y\":4}", p.value("OneWayJson", "out"));
    assertEquals("Ok { x = 3, y = 4 }", Show.plain(p.value("OneWayJson", "parsed")));

    // Wrong field codec type on builder must be caught at compile time!
    String badBuilder =
        """
        module BadBuilder exposing (..)

        import Json.Builder as JB
        import Json.Codec as JC

        type alias User = { id : Int, name : String }

        oops : JC.CodecOf User
        oops =
            derive JC.CodecOf User
                |> JB.toBuilder
                |> JB.withCodec #id JC.string
                |> JB.build
        """;
    assertThrows(ElmTypeError.class, () -> TypeChecker.checkModule(badBuilder, Extensions.GENERICS));

    // TypeScript backend compiles generic JSON codecs cleanly!
    TsProject.Output ts =
        TsProject.build(
            List.of(src),
            new TsProject.Options(
                TsPrinter.Lang.TS, FrameworkTarget.REACT, "one-way-json", null, Extensions.GENERICS));
    assertTrue(ts.files().containsKey("src/OneWayJson.ts"));
  }
}
