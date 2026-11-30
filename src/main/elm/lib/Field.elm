module Field exposing
    ( Field
    , Setter
    , Table
    , compose
    , modify
    , mapGet
    , mapSet
    , Variant
    , preview
    , review
    , isVariant
    , modifyVariant
    , setVariant
    , composeVariant
    , variantField
    )

{-| First-class typed record field lenses (`#age`), field tables (`derive Field.Table User`),
and variant accessors (`Field.Variant`) for reading/updating values inside custom types
(requires `--ext=generics`).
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



-- VARIANT ACCESSORS (FOR CUSTOM TYPES)


{-| A typed accessor for one variant of a custom type: `preview` extracts its payload if it
matches, and `review` rebuilds the variant. Composes cleanly with `#field` lenses via
`Field.variantField`. -}
type alias Variant custom value =
    { preview : custom -> Maybe value
    , review : value -> custom
    }


preview : Variant s a -> s -> Maybe a
preview v s =
    v.preview s


review : Variant s a -> a -> s
review v a =
    v.review a


isVariant : Variant s a -> s -> Bool
isVariant v s =
    case v.preview s of
        Just _ ->
            True

        Nothing ->
            False


modifyVariant : Variant s a -> (a -> a) -> s -> s
modifyVariant v fn s =
    case v.preview s of
        Just a ->
            v.review (fn a)

        Nothing ->
            s


setVariant : Variant s a -> a -> s -> s
setVariant v val s =
    modifyVariant v (\_ -> val) s


composeVariant : Variant s a -> Variant a b -> Variant s b
composeVariant outer inner =
    { preview = \s -> outer.preview s |> Maybe.andThen inner.preview
    , review = \b -> outer.review (inner.review b)
    }


{-| Compose a `Variant s a` with a `#field` lens `Field a b` to read or update a record field
inside a specific custom-type variant without repeating `case` boilerplate. -}
variantField :
    Variant s a
    -> Field a b
    -> { preview : s -> Maybe b, modify : (b -> b) -> s -> s, set : b -> s -> s }
variantField v f =
    { preview = \s -> Maybe.map f.get (v.preview s)
    , modify = \fn s -> modifyVariant v (modify f fn) s
    , set = \val s -> modifyVariant v (f.set val) s
    }
