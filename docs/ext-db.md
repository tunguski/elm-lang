# SQL Row Decoders (`Db.Generic`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`elm server` ships with a pure-Elm SQL library (`Db`) for querying JDBC databases (see the [Server guide](server.md)). Normally, every `SELECT` query requires a hand-written positional decoder (`Db.row Summary |> Db.andMap Db.intColumn |> Db.andMap Db.intColumn |> ...`).

`Db.Generic` derives those positional `Db.RowDecoder`s automatically from any Elm record — while keeping `Db` itself **100% standard Elm 0.19.1**.

---

## 1. Complete `Db.Generic` API

| Function / Type | Signature | Purpose |
| --- | --- | --- |
| `Db.Generic.RowDecoder a` | Opaque type | Derived positional row decoder for record type `a` |
| `Db.Generic.toRowDecoder` | `Db.Generic.RowDecoder a -> Db.RowDecoder a` | Unwrap into a standard `Db.RowDecoder a` for `Db.queryWith` / `Db.decodeRows` |
| `Db.Generic.custom` | `Db.RowDecoder a -> Db.Generic.RowDecoder a` | Wrap any custom single-column or multi-column `Db.RowDecoder a` (for `using [...]`) |

---

## 2. Built-In Column Type Mapping

| Elm field type | `Db` column decoder used | SQL column types |
| --- | --- | --- |
| `Int` | `Db.intColumn` | `INT`, `BIGINT`, `SMALLINT` |
| `Float` | `Db.realColumn` | `DOUBLE`, `FLOAT`, `REAL`, `DECIMAL` |
| `String` | `Db.textColumn` | `VARCHAR`, `TEXT`, `CHAR` |
| `Bool` | `Db.boolColumn` | `BOOLEAN`, `BIT` |
| `Maybe a` | `Db.nullable innerDecoder` | Any nullable SQL column (`NULL` → `Nothing`) |

> **Important:** SQL row decoding is **positional**. The columns in your `SELECT` clause must appear in the **exact same order** as the fields declared in your Elm `type alias`.

---

## 3. Worked Examples

### Example 1: Multiple Leaderboard Queries in an `elm server` Backend

```elm
import Db exposing (Db, RowDecoder, queryWith)
import Db.Generic as DbG


type alias Summary =
    { count : Int
    , totalMs : Int
    , lastUpdate : Int
    }


type alias Game =
    { puzzleId : String
    , difficulty : String
    , elapsedMs : Int
    , solvedAt : Int
    }


type alias RankEntry =
    { player : String
    , elapsedMs : Int
    , solvedAt : Int
    }


summaryQuery : String -> Db (Result String (List Summary))
summaryQuery playerId =
    queryWith
        "SELECT COUNT(*), CAST(COALESCE(SUM(elapsed_ms), 0) AS BIGINT), COALESCE(MAX(solved_at), 0) FROM games WHERE player = ?"
        [ Db.text playerId ]
        (DbG.toRowDecoder (derive DbG.RowDecoder Summary))


gamesQuery : String -> Db (Result String (List Game))
gamesQuery playerId =
    queryWith
        "SELECT COALESCE(puzzle_id, ''), COALESCE(difficulty, ''), elapsed_ms, solved_at FROM games WHERE player = ? ORDER BY solved_at DESC LIMIT 50"
        [ Db.text playerId ]
        (DbG.toRowDecoder (derive DbG.RowDecoder Game))


rankingQuery : String -> Db (Result String (List RankEntry))
rankingQuery puzzleId =
    queryWith
        "SELECT player, MIN(elapsed_ms), MAX(solved_at) FROM games WHERE puzzle_id = ? GROUP BY player ORDER BY MIN(elapsed_ms) ASC LIMIT 100"
        [ Db.text puzzleId ]
        (DbG.toRowDecoder (derive DbG.RowDecoder RankEntry))
```

### Example 2: Nullable SQL Columns (`Maybe`)

Nullable columns work automatically — `NULL` decodes to `Nothing` and non-null values decode to `Just value`:

```elm
import Db exposing (Db, queryWith)
import Db.Generic as DbG


type alias UserRow =
    { id : Int
    , username : String
    , bio : Maybe String
    , lastLoginMs : Maybe Int
    , active : Bool
    }


allUsers : Db (Result String (List UserRow))
allUsers =
    queryWith
        "SELECT id, username, bio, last_login_ms, active FROM users ORDER BY id"
        []
        (DbG.toRowDecoder (derive DbG.RowDecoder UserRow))
```

### Example 3: Custom Enum Column via `using [...]`

Decode a `VARCHAR` status column directly into a typed Elm `Enum`:

```elm
import Db exposing (Db, queryWith)
import Db.Generic as DbG
import Enum


type OrderStatus
    = Pending
    | Paid
    | Shipped
    | Cancelled


statusEnum : Enum.Enum OrderStatus
statusEnum =
    derive Enum.Enum OrderStatus


statusCol : DbG.RowDecoder OrderStatus
statusCol =
    DbG.custom
        (Db.column
            (\val ->
                Db.toText val
                    |> Result.andThen
                        (\s ->
                            Enum.fromStringLower statusEnum s
                                |> Result.fromMaybe ("Unknown order status: " ++ s)
                        )
            )
        )


type alias OrderRow =
    { id : Int
    , customer : String
    , totalCents : Int
    , status : OrderStatus
    }


openOrders : Db (Result String (List OrderRow))
openOrders =
    queryWith
        "SELECT id, customer, total_cents, status FROM orders WHERE status <> 'cancelled'"
        []
        (DbG.toRowDecoder (derive DbG.RowDecoder OrderRow using [ statusCol ]))
```

### Example 4: End-to-End SQL Query → JSON HTTP Response

Combine `Db.Generic` with `Json.Codec` so a full database-backed JSON endpoint takes ~10 lines with zero manual decoding or encoding:

```elm
import Db exposing (Db, map, queryWith)
import Db.Generic as DbG
import Json.Builder as JB
import Json.Codec as JC
import Json.Encode as E
import Server exposing (Response, json)


type alias ScoreRow =
    { player : String
    , games : Int
    , bestMs : Int
    }


scoreCodec : JC.CodecOf ScoreRow
scoreCodec =
    derive JC.CodecOf ScoreRow


leaderboardResponse : Db Response
leaderboardResponse =
    queryWith
        "SELECT player, COUNT(*), MIN(elapsed_ms) FROM games GROUP BY player ORDER BY MIN(elapsed_ms) ASC LIMIT 10"
        []
        (DbG.toRowDecoder (derive DbG.RowDecoder ScoreRow))
        |> map
            (\res ->
                let
                    rows =
                        Result.withDefault [] res
                in
                json (E.encode 0 (E.object [ ( "scores", E.list (JB.encode scoreCodec) rows ) ]))
            )
```

---

## See Also

- [Server & SQL Guide](server.md) — full `elm server` HTTP & JDBC `Db` documentation.
- [JSON Codecs & Builders](ext-json.md) — pair with `Db.Generic` for zero-boilerplate REST APIs.
- [Enums, Tables & Tag Names](ext-enums.md) — typed SQL enum columns.
