module Field exposing
    ( Field
    , Setter
    , Table
    , compose
    , modify
    , mapGet
    , mapSet
    )

{-| First-class typed record field lenses and field tables (requires `--ext=generics`).

A `Field record value` packages a field's name, typed getter, and typed setter.
With `--ext=generics`, `#age` constructs a row-polymorphic `Field { r | age : a } a`,
and `derive Field.Table User` synthesizes a statically typed `{ f1 : Field User T1, ... }`
record (`Fields Field User`).
-}


type alias Field record value =
    { name : String
    , get : record -> value
    , set : value -> record -> record
    }


type alias Setter record value =
    value -> record -> record


protocol Table r where
    kind = fieldTable


compose : Field a b -> Field b c -> Field a c
compose outer inner =
    { name = outer.name ++ "." ++ inner.name
    , get = \a -> inner.get (outer.get a)
    , set = \c a -> outer.set (inner.set c (outer.get a)) a
    }


modify : Field r a -> (a -> a) -> r -> r
modify f fn record =
    f.set (fn (f.get record)) record


mapGet : (a -> a) -> Field r a -> Field r a
mapGet fn f =
    { f | get = \r -> fn (f.get r) }


mapSet : (a -> a) -> Field r a -> Field r a
mapSet fn f =
    { f | set = \v r -> f.set (fn v) r }
