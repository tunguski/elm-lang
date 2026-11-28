module Enum exposing
    ( Enum
    , all
    , toString
    , fromString
    , unionStart
    , variant0
    , unionFinish
    )

{-| Generic derivation for nullary custom types ONLY (requires `--ext=generics`).

Demonstrates a pure-Elm protocol that statically restricts derivation to a subset of types:
any custom type whose variants carry payloads, or any record/primitive, is rejected at
compile time.
-}


type Enum a
    = Enum
        { all : List a
        , toString : a -> String
        , fromString : String -> Maybe a
        }


all : Enum a -> List a
all (Enum e) =
    e.all


toString : Enum a -> a -> String
toString (Enum e) =
    e.toString


fromString : Enum a -> String -> Maybe a
fromString (Enum e) =
    e.fromString


type UnionAcc a match
    = UnionAcc
        { match : match
        , items : List ( String, a )
        }


unionStart : match -> UnionAcc a match
unionStart match =
    UnionAcc { match = match, items = [] }


variant0 : String -> a -> UnionAcc a (String -> rest) -> UnionAcc a rest
variant0 name ctor (UnionAcc acc) =
    UnionAcc
        { match = acc.match name
        , items = acc.items ++ [ ( name, ctor ) ]
        }


unionFinish : UnionAcc a (a -> String) -> Enum a
unionFinish (UnionAcc acc) =
    let
        lookup target pairs =
            case pairs of
                [] ->
                    Nothing

                ( k, v ) :: rest ->
                    if k == target then
                        Just v

                    else
                        lookup target rest
    in
    Enum
        { all = List.map Tuple.second acc.items
        , toString = acc.match
        , fromString = \s -> lookup s acc.items
        }


protocol Enum a where
    unionStart = unionStart
    variant0 = variant0
    unionFinish = unionFinish
