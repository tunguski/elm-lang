module Kv.Codec exposing
    ( Codec
    , FieldCodec
    , RecordCodec(..)
    , RecordBuilder(..)
    , CodecOf
    , BuilderOf
    , custom
    , encode
    , decode
    , string
    , int
    , float
    , bool
    , maybe
    , list
    , toBuilder
    , build
    , parse
    , format
    , rename
    , optional
    , omit
    , withCodec
    , initField
    , compileStart
    , compileField
    , compileFinish
    , wrapRecord
    )

{-| Generic `key=value` line-oriented config codec & builder (requires `--ext=generics`).

Usage:

    settingsCodec : Kv.Codec.CodecOf Settings
    settingsCodec =
        derive Kv.Codec.CodecOf Settings
            |> Kv.Codec.toBuilder
            |> Kv.Codec.optional #theme "light"
            |> Kv.Codec.build

    text = Kv.Codec.format settingsCodec settings
    res  = Kv.Codec.parse settingsCodec text
-}

import Dict exposing (Dict)
import Field exposing (Field)


type Codec a
    = Codec
        { encode : a -> String
        , decode : String -> Result String a
        }


custom : (a -> String) -> (String -> Result String a) -> Codec a
custom enc dec =
    Codec { encode = enc, decode = dec }


encode : Codec a -> a -> String
encode (Codec c) =
    c.encode


decode : Codec a -> String -> Result String a
decode (Codec c) =
    c.decode


string : Codec String
string =
    custom identity Ok


int : Codec Int
int =
    custom String.fromInt
        (\s ->
            case String.toInt (String.trim s) of
                Just n ->
                    Ok n

                Nothing ->
                    Err ("Expected integer, got: " ++ s)
        )


float : Codec Float
float =
    custom String.fromFloat
        (\s ->
            case String.toFloat (String.trim s) of
                Just n ->
                    Ok n

                Nothing ->
                    Err ("Expected float, got: " ++ s)
        )


bool : Codec Bool
bool =
    custom
        (\b ->
            if b then
                "true"

            else
                "false"
        )
        (\s ->
            case String.toLower (String.trim s) of
                "true" ->
                    Ok True

                "yes" ->
                    Ok True

                "1" ->
                    Ok True

                "false" ->
                    Ok False

                "no" ->
                    Ok False

                "0" ->
                    Ok False

                _ ->
                    Err ("Expected boolean, got: " ++ s)
        )


maybe : Codec a -> Codec (Maybe a)
maybe itemCodec =
    custom
        (\m ->
            case m of
                Just v ->
                    encode itemCodec v

                Nothing ->
                    ""
        )
        (\s ->
            if String.trim s == "" then
                Ok Nothing

            else
                Result.map Just (decode itemCodec s)
        )


list : Codec a -> Codec (List a)
list itemCodec =
    let
        traverse xs =
            List.foldr (\x acc -> Result.map2 (::) (decode itemCodec (String.trim x)) acc) (Ok []) xs
    in
    custom
        (\xs -> String.join "," (List.map (encode itemCodec) xs))
        (\s ->
            let
                trimmed =
                    String.trim s
            in
            if trimmed == "" then
                Ok []

            else
                traverse (String.split "," trimmed)
        )


type alias FieldCodec r a =
    { elmName : String
    , kvKey : String
    , get : r -> a
    , set : a -> r -> r
    , encode : a -> String
    , decode : String -> Result String a
    , default : Maybe a
    , omitOnFormat : Bool
    , omitOnParse : Bool
    }


type RecordBuilder r fields
    = RecordBuilder
        { fields : fields
        , compile : fields -> { format : r -> String, parse : Dict String String -> Result String r }
        }


type RecordCodec r fields
    = RecordCodec (RecordBuilder r fields)


type alias CodecOf r =
    RecordCodec r (Fields FieldCodec r)


type alias BuilderOf r =
    RecordBuilder r (Fields FieldCodec r)


initField : Field r a -> Codec a -> FieldCodec r a
initField f c =
    { elmName = f.name
    , kvKey = f.name
    , get = f.get
    , set = f.set
    , encode = encode c
    , decode = decode c
    , default = Nothing
    , omitOnFormat = False
    , omitOnParse = False
    }


type CompileAcc r ctor
    = CompileAcc
        { formatFields : List (r -> Maybe String)
        , parseStep : Dict String String -> Result String ctor
        }


compileStart : ctor -> CompileAcc r ctor
compileStart ctor =
    CompileAcc
        { formatFields = []
        , parseStep = \_ -> Ok ctor
        }


compileField : FieldCodec r a -> CompileAcc r (a -> rest) -> CompileAcc r rest
compileField fc (CompileAcc acc) =
    let
        fmtFn r =
            if fc.omitOnFormat then
                Nothing

            else
                Just (fc.kvKey ++ "=" ++ fc.encode (fc.get r))

        parseVal dict =
            if fc.omitOnParse then
                case fc.default of
                    Just fallback ->
                        Ok fallback

                    Nothing ->
                        Err ("Omitted field '" ++ fc.elmName ++ "' has no default")

            else
                case Dict.get fc.kvKey dict of
                    Just raw ->
                        fc.decode raw

                    Nothing ->
                        case fc.default of
                            Just fallback ->
                                Ok fallback

                            Nothing ->
                                Err ("Missing key: " ++ fc.kvKey)
    in
    CompileAcc
        { formatFields = acc.formatFields ++ [ fmtFn ]
        , parseStep =
            \dict ->
                acc.parseStep dict
                    |> Result.andThen (\fn -> Result.map fn (parseVal dict))
        }


compileFinish : CompileAcc r r -> { format : r -> String, parse : Dict String String -> Result String r }
compileFinish (CompileAcc acc) =
    { format = \r -> String.join "\n" (List.filterMap (\f -> f r) acc.formatFields)
    , parse = acc.parseStep
    }


wrapRecord :
    fields
    -> (fields -> { format : r -> String, parse : Dict String String -> Result String r })
    -> RecordCodec r fields
wrapRecord fields compile =
    RecordCodec (RecordBuilder { fields = fields, compile = compile })


toBuilder : RecordCodec r fields -> RecordBuilder r fields
toBuilder (RecordCodec b) =
    b


build : RecordBuilder r fields -> RecordCodec r fields
build =
    RecordCodec


modify :
    Field fields (FieldCodec r a)
    -> (FieldCodec r a -> FieldCodec r a)
    -> RecordBuilder r fields
    -> RecordBuilder r fields
modify f fn (RecordBuilder b) =
    RecordBuilder { b | fields = f.set (fn (f.get b.fields)) b.fields }


rename : Field fields (FieldCodec r a) -> String -> RecordBuilder r fields -> RecordBuilder r fields
rename f newKey =
    modify f (\fc -> { fc | kvKey = newKey })


optional : Field fields (FieldCodec r a) -> a -> RecordBuilder r fields -> RecordBuilder r fields
optional f fallback =
    modify f (\fc -> { fc | default = Just fallback, omitOnParse = False })


omit : Field fields (FieldCodec r a) -> a -> RecordBuilder r fields -> RecordBuilder r fields
omit f fallback =
    modify f (\fc -> { fc | default = Just fallback, omitOnFormat = True, omitOnParse = True })


withCodec : Field fields (FieldCodec r a) -> Codec a -> RecordBuilder r fields -> RecordBuilder r fields
withCodec f c =
    modify f (\fc -> { fc | encode = encode c, decode = decode c })


format : RecordCodec r fields -> r -> String
format (RecordCodec (RecordBuilder b)) =
    (b.compile b.fields).format


parse : RecordCodec r fields -> String -> Result String r
parse (RecordCodec (RecordBuilder b)) text =
    (b.compile b.fields).parse (parseLines text)


parseLines : String -> Dict String String
parseLines text =
    let
        step line dict =
            let
                trimmed =
                    String.trim line
            in
            if trimmed == "" || String.startsWith "#" trimmed || String.startsWith "--" trimmed then
                dict

            else
                case String.indexes "=" trimmed of
                    i :: _ ->
                        let
                            k =
                                String.trim (String.left i trimmed)

                            v =
                                String.trim (String.dropLeft (i + 1) trimmed)
                        in
                        if k == "" then
                            dict

                        else
                            Dict.insert k v dict

                    [] ->
                        dict
    in
    List.foldl step Dict.empty (String.lines text)


protocol Codec a where
    kind = leaf


protocol CodecOf r where
    fieldProtocol = Codec
    initField = initField
    compileStart = compileStart
    compileField = compileField
    compileFinish = compileFinish
    wrapRecord = wrapRecord


instance Codec String = string
instance Codec Int = int
instance Codec Float = float
instance Codec Bool = bool
instance Codec (Maybe a) = maybe
instance Codec (List a) = list
