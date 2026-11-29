module Json.Codec exposing
    ( Codec
    , FieldCodec
    , RecordCodec(..)
    , RecordBuilder(..)
    , CodecOf
    , BuilderOf
    , EncoderOf
    , DecoderOf
    , FieldEncoder
    , FieldDecoder
    , RecordEncoder(..)
    , RecordDecoder(..)
    , RecordEncoderBuilder(..)
    , RecordDecoderBuilder(..)
    , UnionConfig
    , defaultUnionConfig
    , withUnionConfig
    , custom
    , encode
    , encodeString
    , decoder
    , decodeString
    , decodeValue
    , bimap
    , andThenMap
    , lazy
    , int
    , float
    , string
    , bool
    , char
    , unit
    , value
    , list
    , maybe
    , result
    , dict
    , stringDict
    , intDict
    , set
    , array
    , tuple2
    , tuple3
    , toBuilder
    , build
    , toCodec
    , recordEncode
    , recordEncodeString
    , recordDecoder
    , recordDecodeString
    , recordDecodeValue
    , initField
    , compileStart
    , compileField
    , compileFinish
    , wrapRecord
    , recordStart
    , recordField
    , recordFinish
    , unionStart
    , variant0
    , variant1
    , variant2
    , variant3
    , variant4
    , variant5
    , variant6
    , variant7
    , variant8
    , unionFinish
    , initFieldEncoder
    , encCompileStart
    , encCompileField
    , encCompileFinish
    , wrapRecordEncoder
    , toEncoderBuilder
    , buildEncoder
    , runRecordEncoder
    , initFieldDecoder
    , decCompileStart
    , decCompileField
    , decCompileFinish
    , wrapRecordDecoder
    , toDecoderBuilder
    , buildDecoder
    , runRecordDecoder
    )

{-| Generic bidirectional JSON codecs and statically typed record builders (requires `--ext=generics`).

Usage:

    userCodec : Json.Codec.CodecOf User
    userCodec =
        derive Json.Codec.CodecOf User

    customCodec : Json.Codec.CodecOf User
    customCodec =
        userCodec
            |> Json.Builder.toBuilder
            |> Json.Builder.rename #name "full_name"
            |> Json.Builder.withSetter #name (\v u -> { u | name = String.trim v })
            |> Json.Builder.build
-}

import Array exposing (Array)
import Dict exposing (Dict)
import Field exposing (Field)
import Json.Decode as D
import Json.Encode as E
import Set exposing (Set)


type Codec a
    = Codec
        { encode : a -> E.Value
        , decoder : D.Decoder a
        , unionRebuilder : Maybe (UnionConfig -> Codec a)
        }


type alias UnionConfig =
    { tagField : String
    , argsField : String
    , nullaryAsString : Bool
    , renameTag : String -> String
    , unwrapNewtype : Bool
    , flattenRecordPayload : Bool
    }


defaultUnionConfig : UnionConfig
defaultUnionConfig =
    { tagField = "$tag"
    , argsField = "$args"
    , nullaryAsString = False
    , renameTag = identity
    , unwrapNewtype = False
    , flattenRecordPayload = False
    }


withUnionConfig : (UnionConfig -> UnionConfig) -> Codec a -> Codec a
withUnionConfig transform (Codec c) =
    case c.unionRebuilder of
        Just rebuild ->
            rebuild (transform defaultUnionConfig)

        Nothing ->
            Codec c


custom : (a -> E.Value) -> D.Decoder a -> Codec a
custom enc dec =
    Codec { encode = enc, decoder = dec, unionRebuilder = Nothing }


encode : Codec a -> a -> E.Value
encode (Codec c) =
    c.encode


encodeString : Int -> Codec a -> a -> String
encodeString indent codec val =
    E.encode indent (encode codec val)


decoder : Codec a -> D.Decoder a
decoder (Codec c) =
    c.decoder


decodeString : Codec a -> String -> Result D.Error a
decodeString codec input =
    D.decodeString (decoder codec) input


decodeValue : Codec a -> E.Value -> Result D.Error a
decodeValue codec val =
    D.decodeValue (decoder codec) val


bimap : (b -> a) -> (a -> b) -> Codec a -> Codec b
bimap toA fromA codec =
    custom
        (\b -> encode codec (toA b))
        (D.map fromA (decoder codec))


andThenMap : (b -> a) -> (a -> Result String b) -> Codec a -> Codec b
andThenMap toA fromA codec =
    custom
        (\b -> encode codec (toA b))
        (decoder codec
            |> D.andThen
                (\a ->
                    case fromA a of
                        Ok b ->
                            D.succeed b

                        Err msg ->
                            D.fail msg
                )
        )


lazy : (() -> Codec a) -> Codec a
lazy thunk =
    Codec
        { encode = \a -> encode (thunk ()) a
        , decoder = D.lazy (\() -> decoder (thunk ()))
        , unionRebuilder =
            Just
                (\cfg ->
                    case thunk () of
                        Codec inner ->
                            case inner.unionRebuilder of
                                Just rebuild ->
                                    rebuild cfg

                                Nothing ->
                                    Codec inner
                )
        }



-- PRIMITIVE & CONTAINER CODECS


int : Codec Int
int =
    custom E.int D.int


float : Codec Float
float =
    custom E.float D.float


string : Codec String
string =
    custom E.string D.string


bool : Codec Bool
bool =
    custom E.bool D.bool


char : Codec Char
char =
    andThenMap
        String.fromChar
        (\s ->
            case String.uncons s of
                Just ( c, "" ) ->
                    Ok c

                _ ->
                    Err ("Expected a single-character string, got: " ++ s)
        )
        string


unit : Codec ()
unit =
    custom (\() -> E.null) (D.null ())


value : Codec E.Value
value =
    custom identity D.value


list : Codec a -> Codec (List a)
list itemCodec =
    custom (E.list (encode itemCodec)) (D.list (decoder itemCodec))


maybe : Codec a -> Codec (Maybe a)
maybe itemCodec =
    custom
        (\m ->
            case m of
                Just a ->
                    encode itemCodec a

                Nothing ->
                    E.null
        )
        (D.nullable (decoder itemCodec))


result : Codec e -> Codec a -> Codec (Result e a)
result errCodec okCodec =
    custom
        (\res ->
            case res of
                Ok a ->
                    E.object [ ( "Ok", encode okCodec a ) ]

                Err e ->
                    E.object [ ( "Err", encode errCodec e ) ]
        )
        (D.oneOf
            [ D.field "Ok" (D.map Ok (decoder okCodec))
            , D.field "Err" (D.map Err (decoder errCodec))
            ]
        )


dict : Codec k -> Codec v -> Codec (Dict k v)
dict keyCodec valCodec =
    custom
        (\d ->
            E.list
                (\( k, v ) -> E.list identity [ encode keyCodec k, encode valCodec v ])
                (Dict.toList d)
        )
        (D.list (D.map2 Tuple.pair (D.index 0 (decoder keyCodec)) (D.index 1 (decoder valCodec)))
            |> D.map Dict.fromList
        )


{-| JSON-object codec for `Dict String v` (`{"k": v, ...}`), unlike `dict` which encodes `[[k, v]]`. -}
stringDict : Codec v -> Codec (Dict String v)
stringDict valCodec =
    custom
        (E.dict identity (encode valCodec))
        (D.dict (decoder valCodec))


{-| JSON-object codec for `Dict Int v` with decimal string keys (`{"0": v, "1": v}`). -}
intDict : Codec v -> Codec (Dict Int v)
intDict valCodec =
    custom
        (E.dict String.fromInt (encode valCodec))
        (D.keyValuePairs (decoder valCodec)
            |> D.andThen
                (\pairs ->
                    let
                        parsePair ( k, v ) acc =
                            case ( acc, String.toInt k ) of
                                ( Ok d, Just n ) ->
                                    Ok (Dict.insert n v d)

                                ( Err e, _ ) ->
                                    Err e

                                ( _, Nothing ) ->
                                    Err ("Expected integer object key, got: " ++ k)
                    in
                    case List.foldl parsePair (Ok Dict.empty) pairs of
                        Ok d ->
                            D.succeed d

                        Err err ->
                            D.fail err
                )
        )


set : Codec a -> Codec (Set a)
set itemCodec =
    bimap Set.toList Set.fromList (list itemCodec)


array : Codec a -> Codec (Array a)
array itemCodec =
    custom (E.array (encode itemCodec)) (D.array (decoder itemCodec))


tuple2 : Codec a -> Codec b -> Codec ( a, b )
tuple2 ca cb =
    custom
        (\( a, b ) -> E.list identity [ encode ca a, encode cb b ])
        (D.map2 Tuple.pair (D.index 0 (decoder ca)) (D.index 1 (decoder cb)))


tuple3 : Codec a -> Codec b -> Codec c -> Codec ( a, b, c )
tuple3 ca cb cc =
    custom
        (\( a, b, c ) -> E.list identity [ encode ca a, encode cb b, encode cc c ])
        (D.map3 (\a b c -> ( a, b, c ))
            (D.index 0 (decoder ca))
            (D.index 1 (decoder cb))
            (D.index 2 (decoder cc))
        )



-- DIRECT STRUCTURAL RECORD HOOKS (for nested records inside `Codec a`)


type DirectAcc r ctor
    = DirectAcc
        { encodeFields : List (r -> ( String, E.Value ))
        , decodeCtor : D.Decoder ctor
        }


recordStart : ctor -> DirectAcc r ctor
recordStart ctor =
    DirectAcc { encodeFields = [], decodeCtor = D.succeed ctor }


recordField : Field r a -> Codec a -> DirectAcc r (a -> rest) -> DirectAcc r rest
recordField f ca (DirectAcc acc) =
    DirectAcc
        { encodeFields = acc.encodeFields ++ [ \r -> ( f.name, encode ca (f.get r) ) ]
        , decodeCtor =
            acc.decodeCtor
                |> D.andThen (\fn -> D.map fn (D.field f.name (decoder ca)))
        }


recordFinish : DirectAcc r r -> Codec r
recordFinish (DirectAcc acc) =
    custom
        (\r -> E.object (List.map (\fn -> fn r) acc.encodeFields))
        acc.decodeCtor



-- CUSTOM TYPE (UNION) HOOKS (with customizable UnionConfig!)


type UnionAcc u match
    = UnionAcc
        { makeMatch : UnionConfig -> Int -> match
        , makeDecoders : UnionConfig -> List ( String, D.Decoder u )
        , variantCount : Int
        , singlePayloadDecoder : Maybe (D.Decoder u)
        }


encodeVariant : UnionConfig -> String -> List E.Value -> E.Value
encodeVariant cfg rawTag args =
    let
        tag =
            cfg.renameTag rawTag
    in
    if List.isEmpty args then
        if cfg.nullaryAsString then
            E.string tag

        else
            E.object [ ( cfg.tagField, E.string tag ) ]

    else
        E.object
            [ ( cfg.tagField, E.string tag )
            , ( cfg.argsField, E.list identity args )
            ]


encodeVariant1 : UnionConfig -> Int -> String -> E.Value -> E.Value
encodeVariant1 cfg totalVariants rawTag argVal =
    if cfg.unwrapNewtype && totalVariants == 1 then
        argVal

    else if cfg.flattenRecordPayload then
        case D.decodeValue (D.keyValuePairs D.value) argVal of
            Ok pairs ->
                E.object (( cfg.tagField, E.string (cfg.renameTag rawTag) ) :: pairs)

            Err _ ->
                encodeVariant cfg rawTag [ argVal ]

    else
        encodeVariant cfg rawTag [ argVal ]


unionStart : match -> UnionAcc u match
unionStart matcher =
    UnionAcc
        { makeMatch = \_ _ -> matcher
        , makeDecoders = \_ -> []
        , variantCount = 0
        , singlePayloadDecoder = Nothing
        }


variant0 : String -> u -> UnionAcc u (E.Value -> rest) -> UnionAcc u rest
variant0 rawTag ctor (UnionAcc acc) =
    UnionAcc
        { makeMatch = \cfg total -> acc.makeMatch cfg total (encodeVariant cfg rawTag [])
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg ++ [ ( cfg.renameTag rawTag, D.succeed ctor ) ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant1 : String -> (a -> u) -> Codec a -> UnionAcc u ((a -> E.Value) -> rest) -> UnionAcc u rest
variant1 rawTag ctor c0 (UnionAcc acc) =
    let
        nextCount =
            acc.variantCount + 1

        directDec =
            D.map ctor (decoder c0)
    in
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total (\a0 -> encodeVariant1 cfg total rawTag (encode c0 a0))
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , if cfg.flattenRecordPayload then
                            D.oneOf
                                [ D.field cfg.argsField (D.map ctor (D.index 0 (decoder c0)))
                                , directDec
                                ]

                           else
                            D.field cfg.argsField (D.map ctor (D.index 0 (decoder c0)))
                         )
                       ]
        , variantCount = nextCount
        , singlePayloadDecoder =
            if nextCount == 1 then
                Just directDec

            else
                Nothing
        }


variant2 :
    String
    -> (a -> b -> u)
    -> Codec a
    -> Codec b
    -> UnionAcc u ((a -> b -> E.Value) -> rest)
    -> UnionAcc u rest
variant2 rawTag ctor c0 c1 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total -> acc.makeMatch cfg total (\a0 a1 -> encodeVariant cfg rawTag [ encode c0 a0, encode c1 a1 ])
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map2 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant3 :
    String
    -> (a -> b -> c -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> UnionAcc u ((a -> b -> c -> E.Value) -> rest)
    -> UnionAcc u rest
variant3 rawTag ctor c0 c1 c2 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 ->
                        encodeVariant cfg rawTag [ encode c0 a0, encode c1 a1, encode c2 a2 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map3 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant4 :
    String
    -> (a -> b -> c -> d -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> Codec d
    -> UnionAcc u ((a -> b -> c -> d -> E.Value) -> rest)
    -> UnionAcc u rest
variant4 rawTag ctor c0 c1 c2 c3 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 a3 ->
                        encodeVariant cfg rawTag [ encode c0 a0, encode c1 a1, encode c2 a2, encode c3 a3 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map4 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                                (D.index 3 (decoder c3))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant5 :
    String
    -> (a -> b -> c -> d -> e -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> Codec d
    -> Codec e
    -> UnionAcc u ((a -> b -> c -> d -> e -> E.Value) -> rest)
    -> UnionAcc u rest
variant5 rawTag ctor c0 c1 c2 c3 c4 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 a3 a4 ->
                        encodeVariant cfg
                            rawTag
                            [ encode c0 a0, encode c1 a1, encode c2 a2, encode c3 a3, encode c4 a4 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map5 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                                (D.index 3 (decoder c3))
                                (D.index 4 (decoder c4))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant6 :
    String
    -> (a -> b -> c -> d -> e -> f -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> Codec d
    -> Codec e
    -> Codec f
    -> UnionAcc u ((a -> b -> c -> d -> e -> f -> E.Value) -> rest)
    -> UnionAcc u rest
variant6 rawTag ctor c0 c1 c2 c3 c4 c5 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 a3 a4 a5 ->
                        encodeVariant cfg
                            rawTag
                            [ encode c0 a0, encode c1 a1, encode c2 a2, encode c3 a3, encode c4 a4, encode c5 a5 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map6 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                                (D.index 3 (decoder c3))
                                (D.index 4 (decoder c4))
                                (D.index 5 (decoder c5))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant7 :
    String
    -> (a -> b -> c -> d -> e -> f -> g -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> Codec d
    -> Codec e
    -> Codec f
    -> Codec g
    -> UnionAcc u ((a -> b -> c -> d -> e -> f -> g -> E.Value) -> rest)
    -> UnionAcc u rest
variant7 rawTag ctor c0 c1 c2 c3 c4 c5 c6 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 a3 a4 a5 a6 ->
                        encodeVariant cfg
                            rawTag
                            [ encode c0 a0, encode c1 a1, encode c2 a2, encode c3 a3, encode c4 a4, encode c5 a5, encode c6 a6 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map7 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                                (D.index 3 (decoder c3))
                                (D.index 4 (decoder c4))
                                (D.index 5 (decoder c5))
                                (D.index 6 (decoder c6))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


variant8 :
    String
    -> (a -> b -> c -> d -> e -> f -> g -> h -> u)
    -> Codec a
    -> Codec b
    -> Codec c
    -> Codec d
    -> Codec e
    -> Codec f
    -> Codec g
    -> Codec h
    -> UnionAcc u ((a -> b -> c -> d -> e -> f -> g -> h -> E.Value) -> rest)
    -> UnionAcc u rest
variant8 rawTag ctor c0 c1 c2 c3 c4 c5 c6 c7 (UnionAcc acc) =
    UnionAcc
        { makeMatch =
            \cfg total ->
                acc.makeMatch cfg total
                    (\a0 a1 a2 a3 a4 a5 a6 a7 ->
                        encodeVariant cfg
                            rawTag
                            [ encode c0 a0, encode c1 a1, encode c2 a2, encode c3 a3, encode c4 a4, encode c5 a5, encode c6 a6, encode c7 a7 ]
                    )
        , makeDecoders =
            \cfg ->
                acc.makeDecoders cfg
                    ++ [ ( cfg.renameTag rawTag
                         , D.field cfg.argsField
                            (D.map8 ctor
                                (D.index 0 (decoder c0))
                                (D.index 1 (decoder c1))
                                (D.index 2 (decoder c2))
                                (D.index 3 (decoder c3))
                                (D.index 4 (decoder c4))
                                (D.index 5 (decoder c5))
                                (D.index 6 (decoder c6))
                                (D.index 7 (decoder c7))
                            )
                         )
                       ]
        , variantCount = acc.variantCount + 1
        , singlePayloadDecoder = Nothing
        }


unionFinish : UnionAcc u (u -> E.Value) -> Codec u
unionFinish (UnionAcc acc) =
    let
        buildWith cfg =
            let
                decoders =
                    acc.makeDecoders cfg

                dispatchTag tag =
                    case List.filter (\( t, _ ) -> t == tag) decoders of
                        ( _, dec ) :: _ ->
                            dec

                        [] ->
                            D.fail ("Unknown tag: " ++ tag)

                tagDecoder =
                    case ( cfg.unwrapNewtype && acc.variantCount == 1, acc.singlePayloadDecoder ) of
                        ( True, Just directDec ) ->
                            directDec

                        _ ->
                            if cfg.nullaryAsString then
                                D.oneOf
                                    [ D.string |> D.andThen dispatchTag
                                    , D.field cfg.tagField D.string |> D.andThen dispatchTag
                                    ]

                            else
                                D.field cfg.tagField D.string |> D.andThen dispatchTag
            in
            Codec
                { encode = acc.makeMatch cfg acc.variantCount
                , decoder = tagDecoder
                , unionRebuilder = Just buildWith
                }
    in
    buildWith defaultUnionConfig



-- BUILDER-CAPABLE RECORD CODEC (`CodecOf r` / `BuilderOf r`)


type alias FieldCodec r a =
    { elmName : String
    , jsonKey : String
    , fallbackKeys : List String
    , get : r -> a
    , set : a -> r -> r
    , customSet : Maybe (a -> r -> r)
    , encode : a -> E.Value
    , decode : D.Decoder a
    , default : Maybe a
    , omitOnEncode : Bool
    , omitOnDecode : Bool
    , omitWhen : Maybe (a -> Bool)
    }


type RecordBuilder r fields
    = RecordBuilder
        { fields : fields
        , compile : fields -> Codec r
        , extrasEncode : List ( String, r -> E.Value )
        , extrasDecode : List (D.Decoder (r -> r))
        }


type RecordCodec r fields
    = RecordCodec (RecordBuilder r fields)


type alias CodecOf r =
    RecordCodec r (Fields FieldCodec r)


type alias BuilderOf r =
    RecordBuilder r (Fields FieldCodec r)


initField : Field r a -> Codec a -> FieldCodec r a
initField f ca =
    { elmName = f.name
    , jsonKey = f.name
    , fallbackKeys = []
    , get = f.get
    , set = f.set
    , customSet = Nothing
    , encode = encode ca
    , decode = decoder ca
    , default = Nothing
    , omitOnEncode = False
    , omitOnDecode = False
    , omitWhen = Nothing
    }


type CompileAcc r ctor
    = CompileAcc
        { encodeFields : List (r -> Maybe ( String, E.Value ))
        , decodeStep : D.Decoder ( ctor, r -> r )
        }


compileStart : ctor -> CompileAcc r ctor
compileStart ctor =
    CompileAcc
        { encodeFields = []
        , decodeStep = D.succeed ( ctor, identity )
        }


compileField : FieldCodec r a -> CompileAcc r (a -> rest) -> CompileAcc r rest
compileField fc (CompileAcc acc) =
    let
        encFn r =
            if fc.omitOnEncode then
                Nothing

            else
                let
                    val =
                        fc.get r
                in
                case fc.omitWhen of
                    Just pred ->
                        if pred val then
                            Nothing

                        else
                            Just ( fc.jsonKey, fc.encode val )

                    Nothing ->
                        Just ( fc.jsonKey, fc.encode val )

        keyDecoders =
            List.map (\k -> D.field k fc.decode) (fc.jsonKey :: fc.fallbackKeys)

        valDec =
            if fc.omitOnDecode then
                case fc.default of
                    Just fallback ->
                        D.succeed fallback

                    Nothing ->
                        D.fail ("Omitted field '" ++ fc.elmName ++ "' has no default value")

            else
                case ( fc.fallbackKeys, fc.default ) of
                    ( [], Nothing ) ->
                        D.field fc.jsonKey fc.decode

                    ( _, Just fallback ) ->
                        D.oneOf (keyDecoders ++ [ D.succeed fallback ])

                    ( _, Nothing ) ->
                        D.oneOf keyDecoders
    in
    CompileAcc
        { encodeFields = acc.encodeFields ++ [ encFn ]
        , decodeStep =
            acc.decodeStep
                |> D.andThen
                    (\( fn, patch ) ->
                        valDec
                            |> D.map
                                (\v ->
                                    case fc.customSet of
                                        Just setter ->
                                            ( fn v, \r -> setter v (patch r) )

                                        Nothing ->
                                            ( fn v, patch )
                                )
                    )
        }


compileFinish : CompileAcc r r -> Codec r
compileFinish (CompileAcc acc) =
    custom
        (\r -> E.object (List.filterMap (\f -> f r) acc.encodeFields))
        (acc.decodeStep |> D.map (\( base, patch ) -> patch base))


wrapRecord : fields -> (fields -> Codec r) -> RecordCodec r fields
wrapRecord fields compile =
    RecordCodec
        (RecordBuilder
            { fields = fields
            , compile = compile
            , extrasEncode = []
            , extrasDecode = []
            }
        )


toBuilder : RecordCodec r fields -> RecordBuilder r fields
toBuilder (RecordCodec b) =
    b


build : RecordBuilder r fields -> RecordCodec r fields
build b =
    RecordCodec b


toCodec : RecordCodec r fields -> Codec r
toCodec (RecordCodec (RecordBuilder b)) =
    let
        base =
            b.compile b.fields

        encFn r =
            if List.isEmpty b.extrasEncode then
                encode base r

            else
                let
                    basePairs =
                        case D.decodeValue (D.keyValuePairs D.value) (encode base r) of
                            Ok ps ->
                                ps

                            Err _ ->
                                []

                    extraPairs =
                        List.map (\( k, fn ) -> ( k, fn r )) b.extrasEncode
                in
                E.object (basePairs ++ extraPairs)

        applyExtras decs rec =
            case decs of
                [] ->
                    D.succeed rec

                d :: rest ->
                    d |> D.andThen (\patch -> applyExtras rest (patch rec))

        decFn =
            if List.isEmpty b.extrasDecode then
                decoder base

            else
                decoder base |> D.andThen (applyExtras b.extrasDecode)
    in
    custom encFn decFn


recordEncode : RecordCodec r fields -> r -> E.Value
recordEncode rc =
    encode (toCodec rc)


recordEncodeString : Int -> RecordCodec r fields -> r -> String
recordEncodeString indent rc =
    encodeString indent (toCodec rc)


recordDecoder : RecordCodec r fields -> D.Decoder r
recordDecoder rc =
    decoder (toCodec rc)


recordDecodeString : RecordCodec r fields -> String -> Result D.Error r
recordDecodeString rc =
    decodeString (toCodec rc)


recordDecodeValue : RecordCodec r fields -> E.Value -> Result D.Error r
recordDecodeValue rc =
    decodeValue (toCodec rc)



-- STANDALONE ONE-WAY RECORD ENCODER (`EncoderOf r`) & DECODER (`DecoderOf r`)


type alias FieldEncoder r a =
    { elmName : String
    , jsonKey : String
    , get : r -> a
    , encode : a -> E.Value
    , omit : Bool
    }


type RecordEncoderBuilder r fields
    = RecordEncoderBuilder
        { fields : fields
        , compile : fields -> (r -> List ( String, E.Value ))
        , extras : List ( String, r -> E.Value )
        }


type RecordEncoder r fields
    = RecordEncoder (RecordEncoderBuilder r fields)


type alias EncoderOf r =
    RecordEncoder r (Fields FieldEncoder r)


initFieldEncoder : Field r a -> Codec a -> FieldEncoder r a
initFieldEncoder f ca =
    { elmName = f.name
    , jsonKey = f.name
    , get = f.get
    , encode = encode ca
    , omit = False
    }


encCompileStart : ctor -> List (r -> Maybe ( String, E.Value ))
encCompileStart _ =
    []


encCompileField : FieldEncoder r a -> List (r -> Maybe ( String, E.Value )) -> List (r -> Maybe ( String, E.Value ))
encCompileField fe acc =
    acc
        ++ [ \r ->
                if fe.omit then
                    Nothing

                else
                    Just ( fe.jsonKey, fe.encode (fe.get r) )
           ]


encCompileFinish : List (r -> Maybe ( String, E.Value )) -> (r -> List ( String, E.Value ))
encCompileFinish fns r =
    List.filterMap (\f -> f r) fns


wrapRecordEncoder : fields -> (fields -> (r -> List ( String, E.Value ))) -> RecordEncoder r fields
wrapRecordEncoder fields compile =
    RecordEncoder (RecordEncoderBuilder { fields = fields, compile = compile, extras = [] })


toEncoderBuilder : RecordEncoder r fields -> RecordEncoderBuilder r fields
toEncoderBuilder (RecordEncoder b) =
    b


buildEncoder : RecordEncoderBuilder r fields -> RecordEncoder r fields
buildEncoder b =
    RecordEncoder b


runRecordEncoder : RecordEncoder r fields -> r -> E.Value
runRecordEncoder (RecordEncoder (RecordEncoderBuilder b)) r =
    E.object (b.compile b.fields r ++ List.map (\( k, fn ) -> ( k, fn r )) b.extras)


type alias FieldDecoder r a =
    { elmName : String
    , jsonKey : String
    , set : a -> r -> r
    , customSet : Maybe (a -> r -> r)
    , decode : D.Decoder a
    , default : Maybe a
    , omit : Bool
    }


type RecordDecoderBuilder r fields
    = RecordDecoderBuilder
        { fields : fields
        , compile : fields -> D.Decoder r
        , extras : List (D.Decoder (r -> r))
        }


type RecordDecoder r fields
    = RecordDecoder (RecordDecoderBuilder r fields)


type alias DecoderOf r =
    RecordDecoder r (Fields FieldDecoder r)


initFieldDecoder : Field r a -> Codec a -> FieldDecoder r a
initFieldDecoder f ca =
    { elmName = f.name
    , jsonKey = f.name
    , set = f.set
    , customSet = Nothing
    , decode = decoder ca
    , default = Nothing
    , omit = False
    }


decCompileStart : ctor -> D.Decoder ( ctor, r -> r )
decCompileStart ctor =
    D.succeed ( ctor, identity )


decCompileField : FieldDecoder r a -> D.Decoder ( a -> rest, r -> r ) -> D.Decoder ( rest, r -> r )
decCompileField fd acc =
    let
        valDec =
            if fd.omit then
                case fd.default of
                    Just fallback ->
                        D.succeed fallback

                    Nothing ->
                        D.fail ("Omitted field '" ++ fd.elmName ++ "' has no default value")

            else
                case fd.default of
                    Just fallback ->
                        D.oneOf [ D.field fd.jsonKey fd.decode, D.succeed fallback ]

                    Nothing ->
                        D.field fd.jsonKey fd.decode
    in
    acc
        |> D.andThen
            (\( fn, patch ) ->
                valDec
                    |> D.map
                        (\v ->
                            case fd.customSet of
                                Just setter ->
                                    ( fn v, \r -> setter v (patch r) )

                                Nothing ->
                                    ( fn v, patch )
                        )
            )


decCompileFinish : D.Decoder ( r, r -> r ) -> D.Decoder r
decCompileFinish acc =
    D.map (\( base, patch ) -> patch base) acc


wrapRecordDecoder : fields -> (fields -> D.Decoder r) -> RecordDecoder r fields
wrapRecordDecoder fields compile =
    RecordDecoder (RecordDecoderBuilder { fields = fields, compile = compile, extras = [] })


toDecoderBuilder : RecordDecoder r fields -> RecordDecoderBuilder r fields
toDecoderBuilder (RecordDecoder b) =
    b


buildDecoder : RecordDecoderBuilder r fields -> RecordDecoder r fields
buildDecoder b =
    RecordDecoder b


runRecordDecoder : RecordDecoder r fields -> D.Decoder r
runRecordDecoder (RecordDecoder (RecordDecoderBuilder b)) =
    let
        applyExtras decs rec =
            case decs of
                [] ->
                    D.succeed rec

                d :: rest ->
                    d |> D.andThen (\patch -> applyExtras rest (patch rec))
    in
    if List.isEmpty b.extras then
        b.compile b.fields

    else
        b.compile b.fields |> D.andThen (applyExtras b.extras)



-- PROTOCOLS & DEFAULT INSTANCES


protocol Codec a where
    recordStart = recordStart
    recordField = recordField
    recordFinish = recordFinish
    unionStart = unionStart
    variant0 = variant0
    variant1 = variant1
    variant2 = variant2
    variant3 = variant3
    variant4 = variant4
    variant5 = variant5
    variant6 = variant6
    variant7 = variant7
    variant8 = variant8
    unionFinish = unionFinish
    lazy = lazy


protocol CodecOf r where
    fieldProtocol = Codec
    initField = initField
    compileStart = compileStart
    compileField = compileField
    compileFinish = compileFinish
    wrapRecord = wrapRecord


protocol EncoderOf r where
    fieldProtocol = Codec
    initField = initFieldEncoder
    compileStart = encCompileStart
    compileField = encCompileField
    compileFinish = encCompileFinish
    wrapRecord = wrapRecordEncoder


protocol DecoderOf r where
    fieldProtocol = Codec
    initField = initFieldDecoder
    compileStart = decCompileStart
    compileField = decCompileField
    compileFinish = decCompileFinish
    wrapRecord = wrapRecordDecoder


instance Codec Int = int
instance Codec Float = float
instance Codec String = string
instance Codec Bool = bool
instance Codec Char = char
instance Codec () = unit
instance Codec E.Value = value
instance Codec (List a) = list
instance Codec (Maybe a) = maybe
instance Codec (Result e a) = result
instance Codec (Dict k v) = dict
instance Codec (Set a) = set
instance Codec (Array a) = array
instance Codec ( a, b ) = tuple2
instance Codec ( a, b, c ) = tuple3
