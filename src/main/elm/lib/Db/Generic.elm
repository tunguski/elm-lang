module Db.Generic exposing
    ( RowDecoder
    , toRowDecoder
    , custom
    , int
    , float
    , string
    , bool
    , maybe
    , recordStart
    , recordField
    , recordFinish
    )

{-| Generic positional SQL `Db.RowDecoder` derivation for records (requires `--ext=generics`).

Usage:

    summaryRow : Db.RowDecoder Summary
    summaryRow =
        Db.Generic.toRowDecoder (derive Db.Generic.RowDecoder Summary)
-}

import Db
import Field exposing (Field)


type RowDecoder a
    = RowDecoder (Db.RowDecoder a)


toRowDecoder : RowDecoder a -> Db.RowDecoder a
toRowDecoder (RowDecoder d) =
    d


custom : Db.RowDecoder a -> RowDecoder a
custom =
    RowDecoder


int : RowDecoder Int
int =
    RowDecoder Db.intColumn


float : RowDecoder Float
float =
    RowDecoder Db.realColumn


string : RowDecoder String
string =
    RowDecoder Db.textColumn


bool : RowDecoder Bool
bool =
    RowDecoder Db.boolColumn


maybe : RowDecoder a -> RowDecoder (Maybe a)
maybe (RowDecoder d) =
    RowDecoder (Db.nullable d)


recordStart : ctor -> RowDecoder ctor
recordStart ctor =
    RowDecoder (Db.row ctor)


recordField : Field r a -> RowDecoder a -> RowDecoder (a -> rest) -> RowDecoder rest
recordField _ (RowDecoder col) (RowDecoder acc) =
    RowDecoder (Db.andMap col acc)


recordFinish : RowDecoder r -> RowDecoder r
recordFinish d =
    d


protocol RowDecoder a where
    recordStart = recordStart
    recordField = recordField
    recordFinish = recordFinish


instance RowDecoder Int = int
instance RowDecoder Float = float
instance RowDecoder String = string
instance RowDecoder Bool = bool
instance RowDecoder (Maybe a) = maybe
