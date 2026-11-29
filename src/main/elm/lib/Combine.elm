module Combine exposing
    ( Semigroup
    , combine
    , combineAll
    , customSemigroup
    , semiInt
    , semiFloat
    , semiString
    , semiBool
    , semiMaybe
    , semiList
    , semiSet
    , semiDict
    , semiTuple2
    , semiTuple3
    , semiStart
    , semiField
    , semiFinish
    , Average
    , average
    , customAverage
    , avgFloat
    , avgInt
    , avgTuple2
    , avgTuple3
    , avgStart
    , avgField
    , avgFinish
    )

{-| Structural `Semigroup` (field-by-field record merging, e.g. `CellStyle` overlays) and
`Average` (field-by-field numeric averaging across lists of records, e.g. simulation snapshots)
(requires `--ext=generics`).
-}

import Dict exposing (Dict)
import Field exposing (Field)
import Set exposing (Set)



-- SEMIGROUP (MERGE)


type Semigroup a
    = Semigroup (a -> a -> a)


combine : Semigroup a -> a -> a -> a
combine (Semigroup fn) =
    fn


combineAll : Semigroup a -> a -> List a -> a
combineAll (Semigroup fn) initial items =
    List.foldl (\x acc -> fn acc x) initial items


customSemigroup : (a -> a -> a) -> Semigroup a
customSemigroup =
    Semigroup


semiInt : Semigroup Int
semiInt =
    Semigroup (+)


semiFloat : Semigroup Float
semiFloat =
    Semigroup (+)


semiString : Semigroup String
semiString =
    Semigroup (++)


semiBool : Semigroup Bool
semiBool =
    Semigroup (||)


{-| Right-biased `Maybe` merge: `Just b` overrides `a`; `Nothing` keeps `a`. -}
semiMaybe : Semigroup a -> Semigroup (Maybe a)
semiMaybe _ =
    Semigroup
        (\a b ->
            case b of
                Just _ ->
                    b

                Nothing ->
                    a
        )


semiList : Semigroup a -> Semigroup (List a)
semiList _ =
    Semigroup (++)


semiSet : Semigroup a -> Semigroup (Set comparable)
semiSet _ =
    Semigroup Set.union


semiDict : Semigroup k -> Semigroup v -> Semigroup (Dict comparable v)
semiDict _ _ =
    Semigroup (\a b -> Dict.union b a)


semiTuple2 : Semigroup a -> Semigroup b -> Semigroup ( a, b )
semiTuple2 (Semigroup fa) (Semigroup fb) =
    Semigroup (\( a1, b1 ) ( a2, b2 ) -> ( fa a1 a2, fb b1 b2 ))


semiTuple3 : Semigroup a -> Semigroup b -> Semigroup c -> Semigroup ( a, b, c )
semiTuple3 (Semigroup fa) (Semigroup fb) (Semigroup fc) =
    Semigroup (\( a1, b1, c1 ) ( a2, b2, c2 ) -> ( fa a1 a2, fb b1 b2, fc c1 c2 ))


type SemiAcc r ctor
    = SemiAcc (r -> r -> ctor)


semiStart : ctor -> SemiAcc r ctor
semiStart ctor =
    SemiAcc (\_ _ -> ctor)


semiField : Field r a -> Semigroup a -> SemiAcc r (a -> rest) -> SemiAcc r rest
semiField f (Semigroup comb) (SemiAcc acc) =
    SemiAcc (\r1 r2 -> acc r1 r2 (comb (f.get r1) (f.get r2)))


semiFinish : SemiAcc r r -> Semigroup r
semiFinish (SemiAcc acc) =
    Semigroup acc


protocol Semigroup a where
    recordStart = semiStart
    recordField = semiField
    recordFinish = semiFinish


instance Semigroup Int = semiInt
instance Semigroup Float = semiFloat
instance Semigroup String = semiString
instance Semigroup Bool = semiBool
instance Semigroup (Maybe a) = semiMaybe
instance Semigroup (List a) = semiList
instance Semigroup (Set a) = semiSet
instance Semigroup (Dict k v) = semiDict
instance Semigroup ( a, b ) = semiTuple2
instance Semigroup ( a, b, c ) = semiTuple3



-- AVERAGE (NUMERIC RECORD AVERAGING)


type Average a
    = Average (List a -> a)


average : Average a -> List a -> a
average (Average fn) =
    fn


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
