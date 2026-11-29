module Uniplate exposing
    ( Plate
    , children
    , descend
    , transform
    , transformTopDown
    , rewrite
    , universe
    , leaf
    , selfPlate
    , listPlate
    , maybePlate
    , arrayPlate
    , dictPlate
    , tuple2Plate
    , tuple3Plate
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
    , variant6
    , variant7
    , variant8
    , unionFinish
    )

{-| Generic `Uniplate`-style recursive AST / tree traversal and rewriting (requires `--ext=generics`).

Derive `Uniplate.Plate Expr` once for any recursive custom type and get `children`, `descend`,
bottom-up `transform`, top-down `transformTopDown`, fixed-point `rewrite`, and `universe` for free!

Usage:

    exprPlate : Uniplate.Plate Expr Expr
    exprPlate =
        derive Uniplate.Plate Expr

    simplified = Uniplate.transform exprPlate simplifyStep ast
    allNodes   = Uniplate.universe exprPlate ast
-}

import Array exposing (Array)
import Dict exposing (Dict)
import Field exposing (Field)


type Plate root a
    = Plate
        { children : a -> List root
        , descend : (root -> root) -> a -> a
        }


{-| Direct recursive child nodes of type `a` immediately inside a value. -}
children : Plate a a -> a -> List a
children (Plate p) =
    p.children


{-| Apply `fn` to every direct recursive child node of type `a`, leaving the outer node intact. -}
descend : Plate a a -> (a -> a) -> a -> a
descend (Plate p) =
    p.descend


{-| Bottom-up transformation: transforms all children first, then applies `fn` to the parent. -}
transform : Plate a a -> (a -> a) -> a -> a
transform plate fn node =
    fn (descend plate (transform plate fn) node)


{-| Top-down transformation: applies `fn` to the parent first, then transforms its children. -}
transformTopDown : Plate a a -> (a -> a) -> a -> a
transformTopDown plate fn node =
    descend plate (transformTopDown plate fn) (fn node)


{-| Bottom-up fixed-point rewriting: whenever `rule` returns `Just next`, re-rewrites `next` until
no rule fires anywhere in the tree. -}
rewrite : Plate a a -> (a -> Maybe a) -> a -> a
rewrite plate rule node =
    let
        step n =
            case rule n of
                Just next ->
                    rewrite plate rule next

                Nothing ->
                    n
    in
    transform plate step node


{-| Collect every node in the tree (pre-order, starting with `node` itself). -}
universe : Plate a a -> a -> List a
universe plate node =
    node :: List.concatMap (universe plate) (children plate node)



-- LEAF, SELF, AND CONTAINER INSTANCES


leaf : Plate root a
leaf =
    Plate
        { children = \_ -> []
        , descend = \_ x -> x
        }


{-| Recursive self-occurrence hook: treats a recursive child of the target type as a direct child. -}
selfPlate : (() -> Plate root root) -> Plate root root
selfPlate _ =
    Plate
        { children = \x -> [ x ]
        , descend = \f x -> f x
        }


listPlate : Plate root a -> Plate root (List a)
listPlate (Plate p) =
    Plate
        { children = List.concatMap p.children
        , descend = \f -> List.map (p.descend f)
        }


maybePlate : Plate root a -> Plate root (Maybe a)
maybePlate (Plate p) =
    Plate
        { children =
            \m ->
                case m of
                    Just x ->
                        p.children x

                    Nothing ->
                        []
        , descend = \f -> Maybe.map (p.descend f)
        }


arrayPlate : Plate root a -> Plate root (Array a)
arrayPlate (Plate p) =
    Plate
        { children = \arr -> List.concatMap p.children (Array.toList arr)
        , descend = \f -> Array.map (p.descend f)
        }


dictPlate : Plate root k -> Plate root v -> Plate root (Dict k v)
dictPlate _ (Plate pv) =
    Plate
        { children = \d -> List.concatMap pv.children (Dict.values d)
        , descend = \f -> Dict.map (\_ v -> pv.descend f v)
        }


tuple2Plate : Plate root a -> Plate root b -> Plate root ( a, b )
tuple2Plate (Plate pa) (Plate pb) =
    Plate
        { children = \( a, b ) -> pa.children a ++ pb.children b
        , descend = \f ( a, b ) -> ( pa.descend f a, pb.descend f b )
        }


tuple3Plate : Plate root a -> Plate root b -> Plate root c -> Plate root ( a, b, c )
tuple3Plate (Plate pa) (Plate pb) (Plate pc) =
    Plate
        { children = \( a, b, c ) -> pa.children a ++ pb.children b ++ pc.children c
        , descend = \f ( a, b, c ) -> ( pa.descend f a, pb.descend f b, pc.descend f c )
        }



-- RECORD & UNION HOOKS


type RecAcc root r ctor
    = RecAcc
        { children : List (r -> List root)
        , descend : (root -> root) -> r -> ctor
        }


recordStart : ctor -> RecAcc root r ctor
recordStart ctor =
    RecAcc { children = [], descend = \_ _ -> ctor }


recordField : Field r a -> Plate root a -> RecAcc root r (a -> rest) -> RecAcc root r rest
recordField f (Plate pa) (RecAcc acc) =
    RecAcc
        { children = acc.children ++ [ \r -> pa.children (f.get r) ]
        , descend = \fn r -> acc.descend fn r (pa.descend fn (f.get r))
        }


recordFinish : RecAcc root r r -> Plate root r
recordFinish (RecAcc acc) =
    Plate
        { children = \r -> List.concatMap (\g -> g r) acc.children
        , descend = acc.descend
        }


type alias Step root u =
    ( List root, (root -> root) -> u )


type UnionAcc root u match
    = UnionAcc match


unionStart : match -> UnionAcc root u match
unionStart =
    UnionAcc


variant0 : String -> u -> UnionAcc root u (Step root u -> rest) -> UnionAcc root u rest
variant0 _ ctor (UnionAcc match) =
    UnionAcc (match ( [], \_ -> ctor ))


variant1 :
    String
    -> (a -> u)
    -> Plate root a
    -> UnionAcc root u ((a -> Step root u) -> rest)
    -> UnionAcc root u rest
variant1 _ ctor (Plate p0) (UnionAcc match) =
    UnionAcc (match (\a0 -> ( p0.children a0, \f -> ctor (p0.descend f a0) )))


variant2 :
    String
    -> (a -> b -> u)
    -> Plate root a
    -> Plate root b
    -> UnionAcc root u ((a -> b -> Step root u) -> rest)
    -> UnionAcc root u rest
variant2 _ ctor (Plate p0) (Plate p1) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 ->
                ( p0.children a0 ++ p1.children a1
                , \f -> ctor (p0.descend f a0) (p1.descend f a1)
                )
            )
        )


variant3 :
    String
    -> (a -> b -> c -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> UnionAcc root u ((a -> b -> c -> Step root u) -> rest)
    -> UnionAcc root u rest
variant3 _ ctor (Plate p0) (Plate p1) (Plate p2) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2
                , \f -> ctor (p0.descend f a0) (p1.descend f a1) (p2.descend f a2)
                )
            )
        )


variant4 :
    String
    -> (a -> b -> c -> d -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> Plate root d
    -> UnionAcc root u ((a -> b -> c -> d -> Step root u) -> rest)
    -> UnionAcc root u rest
variant4 _ ctor (Plate p0) (Plate p1) (Plate p2) (Plate p3) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 a3 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2 ++ p3.children a3
                , \f -> ctor (p0.descend f a0) (p1.descend f a1) (p2.descend f a2) (p3.descend f a3)
                )
            )
        )


variant5 :
    String
    -> (a -> b -> c -> d -> e -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> Plate root d
    -> Plate root e
    -> UnionAcc root u ((a -> b -> c -> d -> e -> Step root u) -> rest)
    -> UnionAcc root u rest
variant5 _ ctor (Plate p0) (Plate p1) (Plate p2) (Plate p3) (Plate p4) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 a3 a4 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2 ++ p3.children a3 ++ p4.children a4
                , \f ->
                    ctor
                        (p0.descend f a0)
                        (p1.descend f a1)
                        (p2.descend f a2)
                        (p3.descend f a3)
                        (p4.descend f a4)
                )
            )
        )


variant6 :
    String
    -> (a -> b -> c -> d -> e -> f -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> Plate root d
    -> Plate root e
    -> Plate root f
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> Step root u) -> rest)
    -> UnionAcc root u rest
variant6 _ ctor (Plate p0) (Plate p1) (Plate p2) (Plate p3) (Plate p4) (Plate p5) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 a3 a4 a5 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2 ++ p3.children a3 ++ p4.children a4 ++ p5.children a5
                , \f ->
                    ctor
                        (p0.descend f a0)
                        (p1.descend f a1)
                        (p2.descend f a2)
                        (p3.descend f a3)
                        (p4.descend f a4)
                        (p5.descend f a5)
                )
            )
        )


variant7 :
    String
    -> (a -> b -> c -> d -> e -> f -> g -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> Plate root d
    -> Plate root e
    -> Plate root f
    -> Plate root g
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> g -> Step root u) -> rest)
    -> UnionAcc root u rest
variant7 _ ctor (Plate p0) (Plate p1) (Plate p2) (Plate p3) (Plate p4) (Plate p5) (Plate p6) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 a3 a4 a5 a6 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2 ++ p3.children a3 ++ p4.children a4 ++ p5.children a5 ++ p6.children a6
                , \f ->
                    ctor
                        (p0.descend f a0)
                        (p1.descend f a1)
                        (p2.descend f a2)
                        (p3.descend f a3)
                        (p4.descend f a4)
                        (p5.descend f a5)
                        (p6.descend f a6)
                )
            )
        )


variant8 :
    String
    -> (a -> b -> c -> d -> e -> f -> g -> h -> u)
    -> Plate root a
    -> Plate root b
    -> Plate root c
    -> Plate root d
    -> Plate root e
    -> Plate root f
    -> Plate root g
    -> Plate root h
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> g -> h -> Step root u) -> rest)
    -> UnionAcc root u rest
variant8 _ ctor (Plate p0) (Plate p1) (Plate p2) (Plate p3) (Plate p4) (Plate p5) (Plate p6) (Plate p7) (UnionAcc match) =
    UnionAcc
        (match
            (\a0 a1 a2 a3 a4 a5 a6 a7 ->
                ( p0.children a0 ++ p1.children a1 ++ p2.children a2 ++ p3.children a3 ++ p4.children a4 ++ p5.children a5 ++ p6.children a6 ++ p7.children a7
                , \f ->
                    ctor
                        (p0.descend f a0)
                        (p1.descend f a1)
                        (p2.descend f a2)
                        (p3.descend f a3)
                        (p4.descend f a4)
                        (p5.descend f a5)
                        (p6.descend f a6)
                        (p7.descend f a7)
                )
            )
        )


unionFinish : UnionAcc root u (u -> Step root u) -> Plate root u
unionFinish (UnionAcc fn) =
    Plate
        { children = \u -> Tuple.first (fn u)
        , descend = \f u -> Tuple.second (fn u) f
        }


protocol Plate a where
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
    variant6 = variant6
    variant7 = variant7
    variant8 = variant8
    unionFinish = unionFinish
    lazy = selfPlate


instance Plate Int = leaf
instance Plate Float = leaf
instance Plate String = leaf
instance Plate Bool = leaf
instance Plate Char = leaf
instance Plate () = leaf
instance Plate (List a) = listPlate
instance Plate (Maybe a) = maybePlate
instance Plate (Array a) = arrayPlate
instance Plate (Dict k v) = dictPlate
instance Plate ( a, b ) = tuple2Plate
instance Plate ( a, b, c ) = tuple3Plate
