module Json.Builder exposing
    ( toBuilder
    , build
    , toCodec
    , encode
    , encodeString
    , decoder
    , decodeString
    , decodeValue
    , modify
    , updateFields
    , rename
    , fallbackKey
    , withCodec
    , withEncoder
    , withDecoder
    , withGetter
    , withSetter
    , mapGetter
    , mapSetter
    , optional
    , omit
    , omitEncode
    , omitWhen
    , omitNothing
    , include
    , extraEncode
    , extraDecode
    )

{-| Fluent statically-typed builder modifiers for `Json.Codec.CodecOf r` (requires `--ext=generics`).

Every field modifier accepts a row-polymorphic `#field` lens, checking both field existence
and exact field type at compile time.
-}

import Field exposing (Field)
import Json.Codec as Codec
    exposing
        ( Codec
        , FieldCodec
        , RecordBuilder(..)
        , RecordCodec(..)
        )
import Json.Decode as D
import Json.Encode as E


toBuilder : RecordCodec r fields -> RecordBuilder r fields
toBuilder =
    Codec.toBuilder


build : RecordBuilder r fields -> RecordCodec r fields
build =
    Codec.build


toCodec : RecordCodec r fields -> Codec r
toCodec =
    Codec.toCodec


encode : RecordCodec r fields -> r -> E.Value
encode =
    Codec.recordEncode


encodeString : Int -> RecordCodec r fields -> r -> String
encodeString =
    Codec.recordEncodeString


decoder : RecordCodec r fields -> D.Decoder r
decoder =
    Codec.recordDecoder


decodeString : RecordCodec r fields -> String -> Result D.Error r
decodeString =
    Codec.recordDecodeString


decodeValue : RecordCodec r fields -> E.Value -> Result D.Error r
decodeValue =
    Codec.recordDecodeValue


updateFields : (fields -> fields) -> RecordBuilder r fields -> RecordBuilder r fields
updateFields fn (RecordBuilder b) =
    RecordBuilder { b | fields = fn b.fields }


modify :
    Field fields (FieldCodec r a)
    -> (FieldCodec r a -> FieldCodec r a)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
modify f fn (RecordBuilder b) =
    RecordBuilder { b | fields = f.set (fn (f.get b.fields)) b.fields }


rename : Field fields (FieldCodec r a) -> String -> RecordBuilder r fields -> RecordBuilder r fields
rename f newKey =
    modify f (\fc -> { fc | jsonKey = newKey })


{-| Add a legacy/alias JSON key to try during decoding if the primary key is absent. -}
fallbackKey : Field fields (FieldCodec r a) -> String -> RecordBuilder r fields -> RecordBuilder r fields
fallbackKey f legacyKey =
    modify f (\fc -> { fc | fallbackKeys = fc.fallbackKeys ++ [ legacyKey ] })


withCodec : Field fields (FieldCodec r a) -> Codec a -> RecordBuilder r fields -> RecordBuilder r fields
withCodec f codec =
    modify f (\fc -> { fc | encode = Codec.encode codec, decode = Codec.decoder codec })


withEncoder :
    Field fields (FieldCodec r a)
    -> (a -> E.Value)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
withEncoder f enc =
    modify f (\fc -> { fc | encode = enc })


withDecoder :
    Field fields (FieldCodec r a)
    -> D.Decoder a
    -> RecordBuilder r fields
    -> RecordBuilder r fields
withDecoder f dec =
    modify f (\fc -> { fc | decode = dec })


withGetter :
    Field fields (FieldCodec r a)
    -> (r -> a)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
withGetter f getter =
    modify f (\fc -> { fc | get = getter })


withSetter :
    Field fields (FieldCodec r a)
    -> (a -> r -> r)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
withSetter f setter =
    modify f (\fc -> { fc | customSet = Just setter })


mapGetter :
    Field fields (FieldCodec r a)
    -> (a -> a)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
mapGetter f fn =
    modify f (\fc -> { fc | get = \r -> fn (fc.get r) })


mapSetter :
    Field fields (FieldCodec r a)
    -> (a -> a)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
mapSetter f fn =
    modify f (\fc -> { fc | customSet = Just (\v r -> fc.set (fn v) r) })


optional : Field fields (FieldCodec r a) -> a -> RecordBuilder r fields -> RecordBuilder r fields
optional f fallback =
    modify f (\fc -> { fc | default = Just fallback, omitOnDecode = False })


omit : Field fields (FieldCodec r a) -> a -> RecordBuilder r fields -> RecordBuilder r fields
omit f fallback =
    modify f (\fc -> { fc | default = Just fallback, omitOnEncode = True, omitOnDecode = True })


omitEncode : Field fields (FieldCodec r a) -> RecordBuilder r fields -> RecordBuilder r fields
omitEncode f =
    modify f (\fc -> { fc | omitOnEncode = True })


{-| Omit this field from the encoded JSON object whenever `pred value` is `True`. -}
omitWhen : Field fields (FieldCodec r a) -> (a -> Bool) -> RecordBuilder r fields -> RecordBuilder r fields
omitWhen f pred =
    modify f (\fc -> { fc | omitWhen = Just pred })


{-| Omit a `Maybe a` field from the encoded JSON object when `Nothing`, and default missing/null
keys to `Nothing` when decoding. -}
omitNothing : Field fields (FieldCodec r (Maybe a)) -> RecordBuilder r fields -> RecordBuilder r fields
omitNothing f =
    modify f
        (\fc ->
            { fc
                | default = Just Nothing
                , omitOnDecode = False
                , omitWhen = Just (\m -> m == Nothing)
            }
        )


include : Field fields (FieldCodec r a) -> RecordBuilder r fields -> RecordBuilder r fields
include f =
    modify f (\fc -> { fc | omitOnEncode = False, omitOnDecode = False })


extraEncode : String -> (r -> E.Value) -> RecordBuilder r fields -> RecordBuilder r fields
extraEncode key fn (RecordBuilder b) =
    RecordBuilder { b | extrasEncode = b.extrasEncode ++ [ ( key, fn ) ] }


extraDecode : String -> D.Decoder a -> (a -> r -> r) -> RecordBuilder r fields -> RecordBuilder r fields
extraDecode key dec setter (RecordBuilder b) =
    let
        patchDec =
            D.oneOf
                [ D.field key dec |> D.map setter
                , D.succeed identity
                ]
    in
    RecordBuilder { b | extrasDecode = b.extrasDecode ++ [ patchDec ] }
