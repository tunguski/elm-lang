module Merge exposing
    ( Merger
    , merge
    , mergeAll
    , custom
    , Average
    , average
    , customAverage
    )

{-| Field-by-field record merging (`Merge.Merger`) and numeric record averaging (`Merge.Average`)
(requires `--ext=generics`).

Usage:

    mergeStyle : CellStyle -> CellStyle -> CellStyle
    mergeStyle =
        Merge.merge (derive Merge.Merger CellStyle)

    avgSnapshot : List Snapshot -> Snapshot
    avgSnapshot =
        Merge.average (derive Merge.Average Snapshot)
-}

import Dict exposing (Dict)
import Field exposing (Field)
import Set exposing (Set)



-- RECORD MERGING


type Merger a
    = Merger (a -> a -> a)


{-| Merge two values using a derived or custom `Merger`. For records, each field is merged
according to its type: numbers add, strings/lists append, booleans OR, `Maybe` prefers the
right value when `Just`, sets/dicts union. -}
merge : Merger a -> a -> a -> a
merge (Merger fn) =
    fn


{-| Fold a list of values onto a starting value using a `Merger`. -}
mergeAll : Merger a -> a -> List a -> a
mergeAll (Merger fn) initial items =
    List.foldl (\x acc -> fn acc x) initial items


{-| Define a custom merge rule for a specific type (pass via `using [ ... ]`). -}
custom : (a -> a -> a) -> Merger a
custom =
    Merger


mergeInt : Merger Int
mergeInt =
    Merger (+)


mergeFloat : Merger Float
mergeFloat =
    Merger (+)


mergeString : Merger String
mergeString =
    Merger (++)


mergeBool : Merger Bool
mergeBool =
    Merger (||)


mergeMaybe : Merger a -> Merger (Maybe a)
mergeMaybe _ =
    Merger
        (\a b ->
            case b of
                Just _ ->
                    b

                Nothing ->
                    a
        )


mergeList : Merger a -> Merger (List a)
mergeList _ =
    Merger (++)


mergeSet : Merger a -> Merger (Set comparable)
mergeSet _ =
    Merger Set.union


mergeDict : Merger k -> Merger v -> Merger (Dict comparable v)
mergeDict _ _ =
    Merger (\a b -> Dict.union b a)


mergeTuple2 : Merger a -> Merger b -> Merger ( a, b )
mergeTuple2 (Merger fa) (Merger fb) =
    Merger (\( a1, b1 ) ( a2, b2 ) -> ( fa a1 a2, fb b1 b2 ))


mergeTuple3 : Merger a -> Merger b -> Merger c -> Merger ( a, b, c )
mergeTuple3 (Merger fa) (Merger fb) (Merger fc) =
    Merger (\( a1, b1, c1 ) ( a2, b2, c2 ) -> ( fa a1 a2, fb b1 b2, fc c1 c2 ))


type MergeAcc r ctor
    = MergeAcc (r -> r -> ctor)


mergeStart : ctor -> MergeAcc r ctor
mergeStart ctor =
    MergeAcc (\_ _ -> ctor)


mergeField : Field r a -> Merger a -> MergeAcc r (a -> rest) -> MergeAcc r rest
mergeField f (Merger comb) (MergeAcc acc) =
    MergeAcc (\r1 r2 -> acc r1 r2 (comb (f.get r1) (f.get r2)))


mergeFinish : MergeAcc r r -> Merger r
mergeFinish (MergeAcc acc) =
    Merger acc


protocol Merger a where
    recordStart = mergeStart
    recordField = mergeField
    recordFinish = mergeFinish


instance Merger Int = mergeInt
instance Merger Float = mergeFloat
instance Merger String = mergeString
instance Merger Bool = mergeBool
instance Merger (Maybe a) = mergeMaybe
instance Merger (List a) = mergeList
instance Merger (Set a) = mergeSet
instance Merger (Dict k v) = mergeDict
instance Merger ( a, b ) = mergeTuple2
instance Merger ( a, b, c ) = mergeTuple3



-- NUMERIC RECORD AVERAGING


type Average a
    = Average (List a -> a)


{-| Average a list of numeric records field by field. Returns zero defaults on an empty list. -}
average : Average a -> List a -> a
average (Average fn) =
    fn


{-| Define a custom averaging function for a specific type (pass via `using [ ... ]`). -}
customAverage : (List a -> a) -> Average a
customAverage =
    Average


avgFloat : Average Float
avgFloat =
    Average
        (\xs ->
            case xs of
                [] ->
                    0.0

                _ ->
                    List.sum xs / toFloat (List.length xs)
        )


avgInt : Average Int
avgInt =
    Average
        (\xs ->
            case xs of
                [] ->
                    0

                _ ->
                    round (toFloat (List.sum xs) / toFloat (List.length xs))
        )


avgTuple2 : Average a -> Average b -> Average ( a, b )
avgTuple2 (Average fa) (Average fb) =
    Average (\xs -> ( fa (List.map Tuple.first xs), fb (List.map Tuple.second xs) ))


avgTuple3 : Average a -> Average b -> Average c -> Average ( a, b, c )
avgTuple3 (Average fa) (Average fb) (Average fc) =
    Average
        (\xs ->
            ( fa (List.map (\( a, _, _ ) -> a) xs)
            , fb (List.map (\( _, b, _ ) -> b) xs)
            , fc (List.map (\( _, _, c ) -> c) xs)
            )
        )


type AvgAcc r ctor
    = AvgAcc (List r -> ctor)


avgStart : ctor -> AvgAcc r ctor
avgStart ctor =
    AvgAcc (\_ -> ctor)


avgField : Field r a -> Average a -> AvgAcc r (a -> rest) -> AvgAcc r rest
avgField f (Average avg) (AvgAcc acc) =
    AvgAcc (\rs -> acc rs (avg (List.map f.get rs)))


avgFinish : AvgAcc r r -> Average r
avgFinish (AvgAcc acc) =
    Average acc


protocol Average a where
    recordStart = avgStart
    recordField = avgField
    recordFinish = avgFinish


instance Average Float = avgFloat
instance Average Int = avgInt
instance Average ( a, b ) = avgTuple2
instance Average ( a, b, c ) = avgTuple3
