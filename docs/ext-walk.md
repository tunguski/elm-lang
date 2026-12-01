# Tree & AST Walking (`Walk`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

Whenever you work with a recursive custom type — a formula AST, a Markdown/HTML tree, a threaded comment tree, or a nested menu — you end up writing the same boilerplate recursion in every single pass (collecting references, renaming variables, simplifying expressions, counting nodes).

`Walk` derives a generic tree walker (`Walk.Walker Expr Expr`) **once**, and gives you `children`, `descend`, bottom-up `transform`, top-down `transformTopDown`, fixed-point `rewrite`, and `allNodes` for free.

---

## 1. Quick Start

```elm
import Walk


type Expr
    = Lit Int
    | Var String
    | Neg Expr
    | Add Expr Expr
    | Call String (List Expr)


exprWalker : Walk.Walker Expr Expr
exprWalker =
    derive Walk.Walker Expr
```

Notice `Walk` automatically traverses recursive occurrences even when they sit **inside containers or records**:
- Direct recursion (`Neg Expr`, `Add Expr Expr`)
- Inside `List`, `Maybe`, `Array`, `Dict` values, 2-tuples, and 3-tuples (`Call String (List Expr)`)
- Inside nested records (such as `type Comment = Comment { id : Int, body : String, replies : List Comment }`)

---

## 2. Complete `Walk` API

| Function / Type | Signature | What it does |
| --- | --- | --- |
| `Walk.Walker root a` | Opaque type | Derived structural walker finding `root` children inside `a` |
| `Walk.children` | `Walker a a -> a -> List a` | Direct recursive children immediately inside one node |
| `Walk.descend` | `Walker a a -> (a -> a) -> a -> a` | Apply `fn` to every direct child only, leaving the outer node unchanged |
| `Walk.transform` | `Walker a a -> (a -> a) -> a -> a` | **Bottom-up** transform: transforms all children first, then calls `fn` on the parent |
| `Walk.transformTopDown` | `Walker a a -> (a -> a) -> a -> a` | **Top-down** transform: calls `fn` on the parent first, then transforms its children |
| `Walk.rewrite` | `Walker a a -> (a -> Maybe a) -> a -> a` | **Fixed-point** bottom-up rewrite: whenever `rule` returns `Just next`, re-rewrites `next` until no rule fires anywhere |
| `Walk.allNodes` | `Walker a a -> a -> List a` | Pre-order list of every node in the tree (starting with the root itself) |
| `Walk.leaf` | `Walker root a` | Treat an opaque/external type `a` as a leaf with no recursive children (pass via `using [...]`) |

---

## 3. Choosing the Right Traversal Function

| Goal | Use | Why |
| --- | --- | --- |
| Collect all leaves/references/IDs in a tree | `Walk.allNodes` + `List.filterMap` / `List.concatMap` | Handles all recursion; your helper only matches the 2–3 interesting constructors |
| Rename variables or shift cell references everywhere | `Walk.transform` | Bottom-up single pass; every node is visited once |
| Expand a macro or substitute a subtree before walking inside | `Walk.transformTopDown` | Parent replacement happens before descending into its children |
| Constant folding / algebraic simplification (`Add (Lit 0) x -> x`) | `Walk.rewrite` | Re-applies rules automatically when one simplification unlocks another |
| Custom manual recursion with extra state (like an environment) | `Walk.descend` or `Walk.children` | Visit immediate children without matching every constructor |

---

## 4. Worked Examples

### Example 1: Spreadsheet Formula Dependency Extraction & Reference Shifting

Given an 11-constructor spreadsheet `Expr` AST, **both** dependency extraction (`precedents`) and copy/paste/row-insert reference shifting (`mapRefs`) only match the reference variants — every other constructor (`Lit`, `Unary`, `Binary`, `Func`, etc.) is traversed automatically!

```elm
import Walk


type Expr
    = Lit Float
    | RefE { col : Int, row : Int }
    | RangeE { startCol : Int, startRow : Int, endCol : Int, endRow : Int }
    | NameE String
    | Unary String Expr
    | Binary String Expr Expr
    | Func String (List Expr)


exprWalker : Walk.Walker Expr Expr
exprWalker =
    derive Walk.Walker Expr


-- 1) Extract every referenced cell coordinate in the formula:
referencedCells : Expr -> List ( Int, Int )
referencedCells expr =
    Walk.allNodes exprWalker expr
        |> List.filterMap
            (\node ->
                case node of
                    RefE r ->
                        Just ( r.col, r.row )

                    _ ->
                        Nothing
            )


-- 2) Shift every cell reference by (dCol, dRow) during copy/paste:
shiftRefs : Int -> Int -> Expr -> Expr
shiftRefs dCol dRow =
    Walk.transform exprWalker
        (\node ->
            case node of
                RefE r ->
                    RefE { col = r.col + dCol, row = r.row + dRow }

                RangeE rg ->
                    RangeE
                        { startCol = rg.startCol + dCol
                        , startRow = rg.startRow + dRow
                        , endCol = rg.endCol + dCol
                        , endRow = rg.endRow + dRow
                        }

                _ ->
                    node
        )
```

### Example 2: Constant-Folding & Algebraic Optimizer with `Walk.rewrite`

`Walk.rewrite` runs to a fixed point automatically, so simplifying `Add (Lit 2) (Lit 3)` into `Lit 5` immediately triggers outer rules like `Mul (Lit 1) (Lit 5)` → `Lit 5`:

```elm
import Walk


type Expr
    = Lit Int
    | Var String
    | Add Expr Expr
    | Mul Expr Expr


exprWalker : Walk.Walker Expr Expr
exprWalker =
    derive Walk.Walker Expr


optimize : Expr -> Expr
optimize =
    Walk.rewrite exprWalker
        (\node ->
            case node of
                Add (Lit a) (Lit b) ->
                    Just (Lit (a + b))

                Add (Lit 0) x ->
                    Just x

                Add x (Lit 0) ->
                    Just x

                Mul (Lit a) (Lit b) ->
                    Just (Lit (a * b))

                Mul (Lit 1) x ->
                    Just x

                Mul x (Lit 1) ->
                    Just x

                Mul (Lit 0) _ ->
                    Just (Lit 0)

                Mul _ (Lit 0) ->
                    Just (Lit 0)

                _ ->
                    Nothing
        )

-- optimize (Mul (Lit 1) (Add (Lit 0) (Add (Lit 20) (Lit 22))))  -->  Lit 42
```

### Example 3: Threaded Comment Tree Operations

`Walk` works seamlessly on record-wrapped recursive types like threaded comments:

```elm
import Walk


type Comment
    = Comment
        { id : Int
        , author : String
        , body : String
        , replies : List Comment
        }


commentWalker : Walk.Walker Comment Comment
commentWalker =
    derive Walk.Walker Comment


countComments : Comment -> Int
countComments =
    Walk.allNodes commentWalker >> List.length


maxCommentId : Comment -> Int
maxCommentId root =
    Walk.allNodes commentWalker root
        |> List.map (\(Comment c) -> c.id)
        |> List.maximum
        |> Maybe.withDefault 0


insertReply : Int -> Comment -> Comment -> Comment
insertReply parentId newReply =
    Walk.transform commentWalker
        (\(Comment c) ->
            if c.id == parentId then
                Comment { c | replies = c.replies ++ [ newReply ] }

            else
                Comment c
        )
```

### Example 4: Opaque External Types Inside an AST (`Walk.leaf`)

If your AST contains a field whose type comes from an external module or is opaque (for example `Time.Posix` or `Regex.Regex`), tell `Walk` it has no recursive children with `Walk.leaf`:

```elm
posixLeaf : Walk.Walker MyNode Time.Posix
posixLeaf =
    Walk.leaf

nodeWalker : Walk.Walker MyNode MyNode
nodeWalker =
    derive Walk.Walker MyNode using [ posixLeaf ]
```

---

## See Also

- [Fields & Variants](ext-fields.md) — `Field.Variant` for single-step non-recursive custom-type updates.
- [Enums, Tables & Tag Names](ext-enums.md) — `Enum.TagName` to inspect AST node names for diagnostics and metrics.
