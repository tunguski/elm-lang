module Default exposing
    ( Default
    , value
    , custom
    , int
    , float
    , string
    , bool
    , char
    , unit
    , maybe
    , list
    , array
    , set
    , dict
    , tuple2
    , tuple3
    , recordStart
    , recordField
    , recordFinish
    )

{-| Generic default / empty value derivation for records (requires `--ext=generics`).

Usage:

    emptyUser : User
    emptyUser =
        Default.value (derive Default.Default User)
-}

import Array exposing (Array)
import Dict exposing (Dict)
import Field exposing (Field)
import Set exposing (Set)


type Default a
    = Default a


value : Default a -> a
value (Default x) =
    x


custom : a -> Default a
custom =
    Default


int : Default Int
int =
    Default 0


float : Default Float
float =
    Default 0.0


string : Default String
string =
    Default ""


bool : Default Bool
bool =
    Default False


char : Default Char
char =
    Default ' '


unit : Default ()
unit =
    Default ()


maybe : Default a -> Default (Maybe a)
maybe _ =
    Default Nothing


list : Default a -> Default (List a)
list _ =
    Default []


array : Default a -> Default (Array a)
array _ =
    Default Array.empty


set : Default a -> Default (Set a)
set _ =
    Default Set.empty


dict : Default k -> Default v -> Default (Dict k v)
dict _ _ =
    Default Dict.empty


tuple2 : Default a -> Default b -> Default ( a, b )
tuple2 (Default a) (Default b) =
    Default ( a, b )


tuple3 : Default a -> Default b -> Default c -> Default ( a, b, c )
tuple3 (Default a) (Default b) (Default c) =
    Default ( a, b, c )


recordStart : ctor -> Default ctor
recordStart =
    Default


recordField : Field r a -> Default a -> Default (a -> rest) -> Default rest
recordField _ (Default v) (Default fn) =
    Default (fn v)


recordFinish : Default r -> Default r
recordFinish d =
    d


protocol Default a where
    recordStart = recordStart
    recordField = recordField
    recordFinish = recordFinish


instance Default Int = int
instance Default Float = float
instance Default String = string
instance Default Bool = bool
instance Default Char = char
instance Default () = unit
instance Default (Maybe a) = maybe
instance Default (List a) = list
instance Default (Array a) = array
instance Default (Set a) = set
instance Default (Dict k v) = dict
instance Default ( a, b ) = tuple2
instance Default ( a, b, c ) = tuple3
