module Fuzz.Generic exposing
    ( Fuzzer
    , toFuzzer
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
    , tuple2
    , tuple3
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
    , unionFinish
    )

{-| Generic `Fuzz.Fuzzer` derivation for records and custom types (requires `--ext=generics`).

Usage:

    userFuzzer : Fuzz.Fuzzer User
    userFuzzer =
        Fuzz.Generic.toFuzzer (derive Fuzz.Generic.Fuzzer User)
-}

import Array exposing (Array)
import Field exposing (Field)
import Fuzz


type Fuzzer a
    = Fuzzer (Fuzz.Fuzzer a)


toFuzzer : Fuzzer a -> Fuzz.Fuzzer a
toFuzzer (Fuzzer f) =
    f


custom : Fuzz.Fuzzer a -> Fuzzer a
custom =
    Fuzzer


int : Fuzzer Int
int =
    Fuzzer Fuzz.int


float : Fuzzer Float
float =
    Fuzzer Fuzz.float


string : Fuzzer String
string =
    Fuzzer Fuzz.string


bool : Fuzzer Bool
bool =
    Fuzzer Fuzz.bool


char : Fuzzer Char
char =
    Fuzzer Fuzz.char


unit : Fuzzer ()
unit =
    Fuzzer (Fuzz.constant ())


maybe : Fuzzer a -> Fuzzer (Maybe a)
maybe (Fuzzer f) =
    Fuzzer (Fuzz.maybe f)


list : Fuzzer a -> Fuzzer (List a)
list (Fuzzer f) =
    Fuzzer (Fuzz.list f)


array : Fuzzer a -> Fuzzer (Array a)
array (Fuzzer f) =
    Fuzzer (Fuzz.array f)


tuple2 : Fuzzer a -> Fuzzer b -> Fuzzer ( a, b )
tuple2 (Fuzzer fa) (Fuzzer fb) =
    Fuzzer (Fuzz.pair fa fb)


tuple3 : Fuzzer a -> Fuzzer b -> Fuzzer c -> Fuzzer ( a, b, c )
tuple3 (Fuzzer fa) (Fuzzer fb) (Fuzzer fc) =
    Fuzzer (Fuzz.triple fa fb fc)


recordStart : ctor -> Fuzzer ctor
recordStart ctor =
    Fuzzer (Fuzz.constant ctor)


recordField : Field r a -> Fuzzer a -> Fuzzer (a -> rest) -> Fuzzer rest
recordField _ (Fuzzer fa) (Fuzzer fFn) =
    Fuzzer (Fuzz.map2 (\fn a -> fn a) fFn fa)


recordFinish : Fuzzer r -> Fuzzer r
recordFinish f =
    f


type UnionAcc u match
    = UnionAcc (List (Fuzz.Fuzzer u))


unionStart : match -> UnionAcc u match
unionStart _ =
    UnionAcc []


variant0 : String -> u -> UnionAcc u (u -> rest) -> UnionAcc u rest
variant0 _ ctor (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.constant ctor ])


variant1 : String -> (a -> u) -> Fuzzer a -> UnionAcc u ((a -> u) -> rest) -> UnionAcc u rest
variant1 _ ctor (Fuzzer fa) (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.map ctor fa ])


variant2 : String -> (a -> b -> u) -> Fuzzer a -> Fuzzer b -> UnionAcc u ((a -> b -> u) -> rest) -> UnionAcc u rest
variant2 _ ctor (Fuzzer fa) (Fuzzer fb) (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.map2 ctor fa fb ])


variant3 :
    String
    -> (a -> b -> c -> u)
    -> Fuzzer a
    -> Fuzzer b
    -> Fuzzer c
    -> UnionAcc u ((a -> b -> c -> u) -> rest)
    -> UnionAcc u rest
variant3 _ ctor (Fuzzer fa) (Fuzzer fb) (Fuzzer fc) (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.map3 ctor fa fb fc ])


variant4 :
    String
    -> (a -> b -> c -> d -> u)
    -> Fuzzer a
    -> Fuzzer b
    -> Fuzzer c
    -> Fuzzer d
    -> UnionAcc u ((a -> b -> c -> d -> u) -> rest)
    -> UnionAcc u rest
variant4 _ ctor (Fuzzer fa) (Fuzzer fb) (Fuzzer fc) (Fuzzer fd) (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.map4 ctor fa fb fc fd ])


variant5 :
    String
    -> (a -> b -> c -> d -> e -> u)
    -> Fuzzer a
    -> Fuzzer b
    -> Fuzzer c
    -> Fuzzer d
    -> Fuzzer e
    -> UnionAcc u ((a -> b -> c -> d -> e -> u) -> rest)
    -> UnionAcc u rest
variant5 _ ctor (Fuzzer fa) (Fuzzer fb) (Fuzzer fc) (Fuzzer fd) (Fuzzer fe) (UnionAcc acc) =
    UnionAcc (acc ++ [ Fuzz.map5 ctor fa fb fc fd fe ])


unionFinish : UnionAcc u (u -> u) -> Fuzzer u
unionFinish (UnionAcc fuzzers) =
    Fuzzer (Fuzz.oneOf fuzzers)


protocol Fuzzer a where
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
    unionFinish = unionFinish


instance Fuzzer Int = int
instance Fuzzer Float = float
instance Fuzzer String = string
instance Fuzzer Bool = bool
instance Fuzzer Char = char
instance Fuzzer () = unit
instance Fuzzer (Maybe a) = maybe
instance Fuzzer (List a) = list
instance Fuzzer (Array a) = array
instance Fuzzer ( a, b ) = tuple2
instance Fuzzer ( a, b, c ) = tuple3
