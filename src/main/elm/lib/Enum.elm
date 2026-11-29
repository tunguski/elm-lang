module Enum exposing
    ( Enum
    , all
    , size
    , index
    , fromIndex
    , toString
    , fromString
    , fromStringLower
    , fromBy
    , next
    , Table
    , table
    , get
    , set
    , mapTable
    , toList
    , TagName
    , tagName
    , tagIndex
    , unionStart
    , variant0
    , unionFinish
    , tagStart
    , tagVariant0
    , tagVariant1
    , tagVariant2
    , tagVariant3
    , tagVariant4
    , tagVariant5
    , tagVariant6
    , tagVariant7
    , tagVariant8
    , tagFinish
    )

{-| Generic derivation for nullary custom types (`Enum`) and dense `Array`-backed lookup tables
(`Enum.Table`), plus `TagName` for extracting constructor names/indices from ANY custom type
including payload-carrying unions (requires `--ext=generics`).
-}

import Array exposing (Array)


type Enum a
    = Enum
        { all : List a
        , byIndex : Array a
        , index : a -> Int
        , toString : a -> String
        , fromString : String -> Maybe a
        }


all : Enum a -> List a
all (Enum e) =
    e.all


{-| Number of constructors in the enum. -}
size : Enum a -> Int
size (Enum e) =
    Array.length e.byIndex


{-| Zero-based declaration-order index of a constructor (`O(1)`). -}
index : Enum a -> a -> Int
index (Enum e) =
    e.index


{-| Look up a constructor by its zero-based declaration index (`O(1)`). -}
fromIndex : Enum a -> Int -> Maybe a
fromIndex (Enum e) i =
    Array.get i e.byIndex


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


-- DENSE TOTAL ENUM LOOKUP TABLE (`O(1)` array-backed)


{-| A total map from every constructor of an `Enum a` to a `v`, backed by an `Array v`. -}
type Table a v
    = Table
        { enum : Enum a
        , values : Array v
        , fallback : a -> v
        }


{-| Build a dense `Table` by evaluating `fn` once per constructor in `Enum.all`. -}
table : Enum a -> (a -> v) -> Table a v
table enum fn =
    Table
        { enum = enum
        , values = Array.fromList (List.map fn (all enum))
        , fallback = fn
        }


{-| Read the entry for a constructor (`O(1)`). -}
get : Table a v -> a -> v
get (Table t) k =
    Array.get (index t.enum k) t.values |> Maybe.withDefault (t.fallback k)


{-| Update the entry for a constructor (`O(1)`). -}
set : a -> v -> Table a v -> Table a v
set k v (Table t) =
    Table { t | values = Array.set (index t.enum k) v t.values }


{-| Transform every value in the table. -}
mapTable : (v -> w) -> Table a v -> Table a w
mapTable fn (Table t) =
    Table { enum = t.enum, values = Array.map fn t.values, fallback = \k -> fn (t.fallback k) }


{-| Materialize all `( key, value )` pairs in declaration order. -}
toList : Table a v -> List ( a, v )
toList (Table t) =
    List.map (\k -> ( k, get (Table t) k )) (all t.enum)



-- ENUM DERIVATION HOOKS


type UnionAcc a match
    = UnionAcc
        { match : match
        , items : List ( String, a )
        , nextIdx : Int
        }


unionStart : match -> UnionAcc a match
unionStart match =
    UnionAcc { match = match, items = [], nextIdx = 0 }


variant0 : String -> a -> UnionAcc a (( String, Int ) -> rest) -> UnionAcc a rest
variant0 name ctor (UnionAcc acc) =
    UnionAcc
        { match = acc.match ( name, acc.nextIdx )
        , items = acc.items ++ [ ( name, ctor ) ]
        , nextIdx = acc.nextIdx + 1
        }


unionFinish : UnionAcc a (a -> ( String, Int )) -> Enum a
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

        allItems =
            List.map Tuple.second acc.items
    in
    Enum
        { all = allItems
        , byIndex = Array.fromList allItems
        , index = \x -> Tuple.second (acc.match x)
        , toString = \x -> Tuple.first (acc.match x)
        , fromString = \s -> lookup s acc.items
        }


protocol Enum a where
    unionStart = unionStart
    variant0 = variant0
    unionFinish = unionFinish



-- TAGNAME PROTOCOL (for ANY custom type, including payload-carrying unions)


{-| Constructor name and declaration index extractor for any custom type (0..8 payload args). -}
type TagName a
    = TagName (a -> ( String, Int ))


{-| The constructor name of a union value (e.g. `"Slider"`, `"User"`). -}
tagName : TagName a -> a -> String
tagName (TagName fn) v =
    Tuple.first (fn v)


{-| The zero-based declaration index of a union value's constructor. -}
tagIndex : TagName a -> a -> Int
tagIndex (TagName fn) v =
    Tuple.second (fn v)


type TagAcc a match
    = TagAcc
        { match : match
        , nextIdx : Int
        }


tagStart : match -> TagAcc a match
tagStart match =
    TagAcc { match = match, nextIdx = 0 }


tagVariant0 : String -> u -> TagAcc u (( String, Int ) -> rest) -> TagAcc u rest
tagVariant0 name _ (TagAcc acc) =
    TagAcc { match = acc.match ( name, acc.nextIdx ), nextIdx = acc.nextIdx + 1 }


tagVariant1 : String -> (a -> u) -> TagAcc u ((a -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant1 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant2 : String -> (a -> b -> u) -> TagAcc u ((a -> b -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant2 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant3 : String -> (a -> b -> c -> u) -> TagAcc u ((a -> b -> c -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant3 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant4 : String -> (a -> b -> c -> d -> u) -> TagAcc u ((a -> b -> c -> d -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant4 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant5 : String -> (a -> b -> c -> d -> e -> u) -> TagAcc u ((a -> b -> c -> d -> e -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant5 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant6 : String -> (a -> b -> c -> d -> e -> f -> u) -> TagAcc u ((a -> b -> c -> d -> e -> f -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant6 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ _ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant7 : String -> (a -> b -> c -> d -> e -> f -> g -> u) -> TagAcc u ((a -> b -> c -> d -> e -> f -> g -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant7 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ _ _ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagVariant8 : String -> (a -> b -> c -> d -> e -> f -> g -> h -> u) -> TagAcc u ((a -> b -> c -> d -> e -> f -> g -> h -> ( String, Int )) -> rest) -> TagAcc u rest
tagVariant8 name _ (TagAcc acc) =
    TagAcc { match = acc.match (\_ _ _ _ _ _ _ _ -> ( name, acc.nextIdx )), nextIdx = acc.nextIdx + 1 }


tagFinish : TagAcc u (u -> ( String, Int )) -> TagName u
tagFinish (TagAcc acc) =
    TagName acc.match


protocol TagName a where
    variantArgs = ignore
    unionStart = tagStart
    variant0 = tagVariant0
    variant1 = tagVariant1
    variant2 = tagVariant2
    variant3 = tagVariant3
    variant4 = tagVariant4
    variant5 = tagVariant5
    variant6 = tagVariant6
    variant7 = tagVariant7
    variant8 = tagVariant8
    unionFinish = tagFinish
