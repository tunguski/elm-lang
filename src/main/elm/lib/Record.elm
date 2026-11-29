module Record exposing
    ( Table
    , Leaf
    , keys
    , values
    , toPairs
    , mapValues
    , mapWithKey
    , fromDict
    , foldl
    , leaf
    , recordStart
    , recordField
    , recordFinish
    )

{-| Generic homogeneous record reflection (requires `--ext=generics`).

Derives `Record.Table r v` for any record `r` whose fields all share the same value type `v`
(e.g. a color `Palette` of `String`s or an `I18n` table of `String`s). Non-homogeneous records are
rejected at compile time.

Usage:

    paletteTable : Record.Table Palette String
    paletteTable =
        derive Record.Table Palette

    cssVars = Record.toPairs paletteTable palette
-}

import Dict exposing (Dict)
import Field exposing (Field)


type Table r v
    = Table
        { keys : List String
        , toPairs : r -> List ( String, v )
        , mapWithKey : (String -> v -> v) -> r -> r
        }


type Leaf v
    = Leaf


leaf : Leaf v
leaf =
    Leaf


leafString : Leaf String
leafString =
    Leaf


leafInt : Leaf Int
leafInt =
    Leaf


leafFloat : Leaf Float
leafFloat =
    Leaf


leafBool : Leaf Bool
leafBool =
    Leaf


leafChar : Leaf Char
leafChar =
    Leaf


leafMaybe : Leaf a -> Leaf (Maybe a)
leafMaybe _ =
    Leaf


leafList : Leaf a -> Leaf (List a)
leafList _ =
    Leaf


keys : Table r v -> List String
keys (Table t) =
    t.keys


values : Table r v -> r -> List v
values (Table t) r =
    List.map Tuple.second (t.toPairs r)


toPairs : Table r v -> r -> List ( String, v )
toPairs (Table t) =
    t.toPairs


mapWithKey : Table r v -> (String -> v -> v) -> r -> r
mapWithKey (Table t) =
    t.mapWithKey


mapValues : Table r v -> (v -> v) -> r -> r
mapValues t fn =
    mapWithKey t (\_ v -> fn v)


fromDict : Table r v -> Dict String v -> r -> r
fromDict t dict =
    mapWithKey t (\k current -> Dict.get k dict |> Maybe.withDefault current)


foldl : Table r v -> (String -> v -> acc -> acc) -> acc -> r -> acc
foldl t fn init r =
    List.foldl (\( k, v ) acc -> fn k v acc) init (toPairs t r)


type Acc r v ctor
    = Acc
        { keys : List String
        , getters : List (r -> ( String, v ))
        , rebuild : (String -> v -> v) -> r -> ctor
        }


recordStart : ctor -> Acc r v ctor
recordStart ctor =
    Acc
        { keys = []
        , getters = []
        , rebuild = \_ _ -> ctor
        }


recordField : Field r v -> Leaf v -> Acc r v (v -> rest) -> Acc r v rest
recordField f _ (Acc acc) =
    Acc
        { keys = acc.keys ++ [ f.name ]
        , getters = acc.getters ++ [ \r -> ( f.name, f.get r ) ]
        , rebuild = \fn r -> acc.rebuild fn r (fn f.name (f.get r))
        }


recordFinish : Acc r v r -> Table r v
recordFinish (Acc acc) =
    Table
        { keys = acc.keys
        , toPairs = \r -> List.map (\g -> g r) acc.getters
        , mapWithKey = acc.rebuild
        }


protocol Leaf a where
    kind = leaf


protocol Table r where
    fieldProtocol = Leaf
    recordStart = recordStart
    recordField = recordField
    recordFinish = recordFinish


instance Leaf String = leafString
instance Leaf Int = leafInt
instance Leaf Float = leafFloat
instance Leaf Bool = leafBool
instance Leaf Char = leafChar
instance Leaf (Maybe a) = leafMaybe
instance Leaf (List a) = leafList
