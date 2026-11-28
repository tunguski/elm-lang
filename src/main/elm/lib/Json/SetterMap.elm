module Json.SetterMap exposing
    ( SetterMap
    , Setter
    , toDict
    , keys
    , applyField
    , applyObject
    , withField
    , rename
    , remove
    , recordStart
    , recordField
    , recordFinish
    )

{-| A statically typed runtime map `String -> (Json.Value -> r -> Result Error r)` for any
record `r` (requires `--ext=generics`).

Derive directly via:

    userSetters : Json.SetterMap.SetterMap User
    userSetters =
        derive Json.SetterMap.SetterMap User
-}

import Dict exposing (Dict)
import Field exposing (Field)
import Json.Codec as Codec exposing (Codec)
import Json.Decode as D
import Json.Encode as E


type alias Setter r =
    E.Value -> r -> Result D.Error r


type SetterMap r
    = SetterMap (Dict String (Setter r))


toDict : SetterMap r -> Dict String (Setter r)
toDict (SetterMap d) =
    d


keys : SetterMap r -> List String
keys (SetterMap d) =
    Dict.keys d


applyField : String -> E.Value -> SetterMap r -> r -> Result D.Error r
applyField key rawVal (SetterMap d) record =
    case Dict.get key d of
        Just setter ->
            setter rawVal record

        Nothing ->
            D.decodeValue (D.fail ("Unknown field: " ++ key)) rawVal


applyObject : E.Value -> SetterMap r -> r -> Result D.Error r
applyObject rawObj sm record =
    case D.decodeValue (D.keyValuePairs D.value) rawObj of
        Err e ->
            Err e

        Ok pairs ->
            applyPairs pairs sm record


applyPairs : List ( String, E.Value ) -> SetterMap r -> r -> Result D.Error r
applyPairs pairs sm record =
    case pairs of
        [] ->
            Ok record

        ( k, v ) :: rest ->
            case applyField k v sm record of
                Ok next ->
                    applyPairs rest sm next

                Err e ->
                    Err e


withField : Field r a -> D.Decoder a -> SetterMap r -> SetterMap r
withField f dec (SetterMap d) =
    SetterMap
        (Dict.insert f.name
            (\rawVal r -> Result.map (\v -> f.set v r) (D.decodeValue dec rawVal))
            d
        )


rename : String -> String -> SetterMap r -> SetterMap r
rename oldKey newKey (SetterMap d) =
    case Dict.get oldKey d of
        Just setter ->
            SetterMap (d |> Dict.remove oldKey |> Dict.insert newKey setter)

        Nothing ->
            SetterMap d


remove : String -> SetterMap r -> SetterMap r
remove key (SetterMap d) =
    SetterMap (Dict.remove key d)


recordStart : ctor -> Dict String (Setter r)
recordStart _ =
    Dict.empty


recordField : Field r a -> Codec a -> Dict String (Setter r) -> Dict String (Setter r)
recordField f codec acc =
    Dict.insert f.name
        (\rawVal r -> Result.map (\v -> f.set v r) (D.decodeValue (Codec.decoder codec) rawVal))
        acc


recordFinish : Dict String (Setter r) -> SetterMap r
recordFinish d =
    SetterMap d


protocol SetterMap r where
    fieldProtocol = Codec.Codec
    recordStart = recordStart
    recordField = recordField
    recordFinish = recordFinish
