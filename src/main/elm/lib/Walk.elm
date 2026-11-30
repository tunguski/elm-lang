module Walk exposing
    ( Walker
    , children
    , descend
    , transform
    , transformTopDown
    , rewrite
    , allNodes
    , leaf
    )

{-| Generic recursive tree and syntax-tree traversal and rewriting (requires `--ext=generics`).

Derive `Walk.Walker Expr` once for any recursive custom type and get `children`, `descend`,
bottom-up `transform`, top-down `transformTopDown`, fixed-point `rewrite`, and `allNodes`
without writing manual recursive boilerplate.

Usage:

    exprWalker : Walk.Walker Expr Expr
    exprWalker =
        derive Walk.Walker Expr

    simplified = Walk.transform exprWalker simplifyStep ast
    nodes      = Walk.allNodes exprWalker ast
-}

import Array exposing (Array)
import Dict exposing (Dict)
import Field exposing (Field)


type Walker root a
    = Walker
        { children : a -> List root
        , descend : (root -> root) -> a -> a
        }


{-| Direct recursive child nodes of type `a` immediately inside a value. -}
children : Walker a a -> a -> List a
children (Walker p) =
    p.children


{-| Apply `fn` to every direct recursive child node of type `a`, leaving the outer node intact. -}
descend : Walker a a -> (a -> a) -> a -> a
descend (Walker p) =
    p.descend


{-| Bottom-up transformation: transforms all children first, then applies `fn` to the parent. -}
transform : Walker a a -> (a -> a) -> a -> a
transform walker fn node =
    fn (descend walker (transform walker fn) node)


{-| Top-down transformation: applies `fn` to the parent first, then transforms its children. -}
transformTopDown : Walker a a -> (a -> a) -> a -> a
transformTopDown walker fn node =
    descend walker (transformTopDown walker fn) (fn node)


{-| Bottom-up fixed-point rewriting: whenever `rule` returns `Just next`, re-rewrites `next` until
no rule fires anywhere in the tree. -}
rewrite : Walker a a -> (a -> Maybe a) -> a -> a
rewrite walker rule node =
    let
        step n =
            case rule n of
                Just next ->
                    rewrite walker rule next

                Nothing ->
                    n
    in
    transform walker step node


{-| Collect every node in the tree (pre-order, starting with `node` itself). -}
allNodes : Walker a a -> a -> List a
allNodes walker node =
    node :: List.concatMap (allNodes walker) (children walker node)



-- LEAF, SELF, AND CONTAINER INSTANCES (INTERNAL)


{-| Treat a value of type `a` as a leaf with no recursive children (pass via `using [ ... ]` for
opaque custom types). -}
leaf : Walker root a
leaf =
    Walker
        { children = \_ -> []
        , descend = \_ x -> x
        }


selfWalk : (() -> Walker root root) -> Walker root root
selfWalk _ =
    Walker
        { children = \x -> [ x ]
        , descend = \f x -> f x
        }


listWalk : Walker root a -> Walker root (List a)
listWalk (Walker p) =
    Walker
        { children = List.concatMap p.children
        , descend = \f -> List.map (p.descend f)
        }


maybeWalk : Walker root a -> Walker root (Maybe a)
maybeWalk (Walker p) =
    Walker
        { children =
            \m ->
                case m of
                    Just x ->
                        p.children x

                    Nothing ->
                        []
        , descend = \f -> Maybe.map (p.descend f)
        }


arrayWalk : Walker root a -> Walker root (Array a)
arrayWalk (Walker p) =
    Walker
        { children = \arr -> List.concatMap p.children (Array.toList arr)
        , descend = \f -> Array.map (p.descend f)
        }


dictWalk : Walker root k -> Walker root v -> Walker root (Dict k v)
dictWalk _ (Walker pv) =
    Walker
        { children = \d -> List.concatMap pv.children (Dict.values d)
        , descend = \f -> Dict.map (\_ v -> pv.descend f v)
        }


tuple2Walk : Walker root a -> Walker root b -> Walker root ( a, b )
tuple2Walk (Walker pa) (Walker pb) =
    Walker
        { children = \( a, b ) -> pa.children a ++ pb.children b
        , descend = \f ( a, b ) -> ( pa.descend f a, pb.descend f b )
        }


tuple3Walk : Walker root a -> Walker root b -> Walker root c -> Walker root ( a, b, c )
tuple3Walk (Walker pa) (Walker pb) (Walker pc) =
    Walker
        { children = \( a, b, c ) -> pa.children a ++ pb.children b ++ pc.children c
        , descend = \f ( a, b, c ) -> ( pa.descend f a, pb.descend f b, pc.descend f c )
        }



-- RECORD & UNION HOOKS (INTERNAL)


type RecAcc root r ctor
    = RecAcc
        { children : List (r -> List root)
        , descend : (root -> root) -> r -> ctor
        }


recordStart : ctor -> RecAcc root r ctor
recordStart ctor =
    RecAcc { children = [], descend = \_ _ -> ctor }


recordField : Field r a -> Walker root a -> RecAcc root r (a -> rest) -> RecAcc root r rest
recordField f (Walker pa) (RecAcc acc) =
    RecAcc
        { children = acc.children ++ [ \r -> pa.children (f.get r) ]
        , descend = \fn r -> acc.descend fn r (pa.descend fn (f.get r))
        }


recordFinish : RecAcc root r r -> Walker root r
recordFinish (RecAcc acc) =
    Walker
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
    -> Walker root a
    -> UnionAcc root u ((a -> Step root u) -> rest)
    -> UnionAcc root u rest
variant1 _ ctor (Walker p0) (UnionAcc match) =
    UnionAcc (match (\a0 -> ( p0.children a0, \f -> ctor (p0.descend f a0) )))


variant2 :
    String
    -> (a -> b -> u)
    -> Walker root a
    -> Walker root b
    -> UnionAcc root u ((a -> b -> Step root u) -> rest)
    -> UnionAcc root u rest
variant2 _ ctor (Walker p0) (Walker p1) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> UnionAcc root u ((a -> b -> c -> Step root u) -> rest)
    -> UnionAcc root u rest
variant3 _ ctor (Walker p0) (Walker p1) (Walker p2) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> Walker root d
    -> UnionAcc root u ((a -> b -> c -> d -> Step root u) -> rest)
    -> UnionAcc root u rest
variant4 _ ctor (Walker p0) (Walker p1) (Walker p2) (Walker p3) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> Walker root d
    -> Walker root e
    -> UnionAcc root u ((a -> b -> c -> d -> e -> Step root u) -> rest)
    -> UnionAcc root u rest
variant5 _ ctor (Walker p0) (Walker p1) (Walker p2) (Walker p3) (Walker p4) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> Walker root d
    -> Walker root e
    -> Walker root f
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> Step root u) -> rest)
    -> UnionAcc root u rest
variant6 _ ctor (Walker p0) (Walker p1) (Walker p2) (Walker p3) (Walker p4) (Walker p5) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> Walker root d
    -> Walker root e
    -> Walker root f
    -> Walker root g
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> g -> Step root u) -> rest)
    -> UnionAcc root u rest
variant7 _ ctor (Walker p0) (Walker p1) (Walker p2) (Walker p3) (Walker p4) (Walker p5) (Walker p6) (UnionAcc match) =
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
    -> Walker root a
    -> Walker root b
    -> Walker root c
    -> Walker root d
    -> Walker root e
    -> Walker root f
    -> Walker root g
    -> Walker root h
    -> UnionAcc root u ((a -> b -> c -> d -> e -> f -> g -> h -> Step root u) -> rest)
    -> UnionAcc root u rest
variant8 _ ctor (Walker p0) (Walker p1) (Walker p2) (Walker p3) (Walker p4) (Walker p5) (Walker p6) (Walker p7) (UnionAcc match) =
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


unionFinish : UnionAcc root u (u -> Step root u) -> Walker root u
unionFinish (UnionAcc fn) =
    Walker
        { children = \u -> Tuple.first (fn u)
        , descend = \f u -> Tuple.second (fn u) f
        }


protocol Walker a where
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
    lazy = selfWalk


instance Walker Int = leaf
instance Walker Float = leaf
instance Walker String = leaf
instance Walker Bool = leaf
instance Walker Char = leaf
instance Walker () = leaf
instance Walker (List a) = listWalk
instance Walker (Maybe a) = maybeWalk
instance Walker (Array a) = arrayWalk
instance Walker (Dict k v) = dictWalk
instance Walker ( a, b ) = tuple2Walk
instance Walker ( a, b, c ) = tuple3Walk
