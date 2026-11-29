module Prism exposing
    ( Prism
    , preview
    , review
    , modify
    , set
    , isMatch
    , compose
    , composeField
    )

{-| First-class union optics (`Prism s a`) that compose cleanly with `#field` lenses (`Field a b`)
(requires `--ext=generics`).

Usage:

    equipmentPrism : Prism ItemKind EquipStats
    equipmentPrism =
        { preview = \k -> case k of Equipment e -> Just e; _ -> Nothing
        , review = Equipment
        }

    equipDamage : Prism ItemKind Int
    equipDamage =
        Prism.composeField equipmentPrism #damage

    boosted = Prism.modify equipDamage (\d -> d + 2) itemKind
-}

import Field exposing (Field)


type alias Prism s a =
    { preview : s -> Maybe a
    , review : a -> s
    }


preview : Prism s a -> s -> Maybe a
preview p s =
    p.preview s


review : Prism s a -> a -> s
review p a =
    p.review a


isMatch : Prism s a -> s -> Bool
isMatch p s =
    case p.preview s of
        Just _ ->
            True

        Nothing ->
            False


modify : Prism s a -> (a -> a) -> s -> s
modify p fn s =
    case p.preview s of
        Just a ->
            p.review (fn a)

        Nothing ->
            s


set : Prism s a -> a -> s -> s
set p v s =
    modify p (\_ -> v) s


{-| Compose two prisms (`Prism s a` and `Prism a b`) into `Prism s b`. -}
compose : Prism s a -> Prism a b -> Prism s b
compose outer inner =
    { preview = \s -> outer.preview s |> Maybe.andThen inner.preview
    , review = \b -> outer.review (inner.review b)
    }


{-| Compose a `Prism s a` with a `#field` lens `Field a b` to read/update a record field inside a
specific union variant without re-writing pattern-matching boilerplate. -}
composeField : Prism s a -> Field a b -> { preview : s -> Maybe b, modify : (b -> b) -> s -> s, set : b -> s -> s }
composeField p f =
    { preview = \s -> Maybe.map f.get (p.preview s)
    , modify = \fn s -> modify p (Field.modify f fn) s
    , set = \v s -> modify p (f.set v) s
    }
