module Enum exposing
    ( Enum
    , all
    , toString
    , fromString
    , fromStringLower
    , fromBy
    , next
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


{-| Case-insensitive lookup by constructor name (matches lowercased strings). -}
fromStringLower : Enum a -> String -> Maybe a
fromStringLower enum s =
    fromBy enum (toString enum >> String.toLower) (String.toLower s)


{-| Inverse of any custom label function `a -> String` over `Enum.all`. -}
fromBy : Enum a -> (a -> String) -> String -> Maybe a
fromBy (Enum e) label target =
    let
        go items =
            case items of
                [] ->
                    Nothing

                x :: rest ->
                    if label x == target then
                        Just x

                    else
                        go rest
    in
    go e.all


{-| Cyclic successor over `Enum.all` (wraps from last back to first). -}
next : Enum a -> a -> a
next (Enum e) current =
    let
        go first items =
            case items of
                [] ->
                    current

                x :: y :: rest ->
                    if x == current then
                        y

                    else
                        go first (y :: rest)

                [ x ] ->
                    if x == current then
                        first

                    else
                        current
    in
    case e.all of
        [] ->
            current

        first :: _ ->
            go first e.all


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
