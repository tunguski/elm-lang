# Generic Test Fuzzers (`Fuzz.Generic`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`elm test` supports property-based fuzz testing via `Test.fuzz` / `Test.fuzz2` / `Test.fuzz3` and the standard `Fuzz` module. Writing custom `Fuzz.Fuzzer` generators for every domain record and custom type by hand is tedious, so teams often stop at hardcoded unit tests.

`Fuzz.Generic` derives a `Fuzz.Fuzzer` automatically for **any record or custom type** — while keeping `Fuzz` itself **100% standard Elm 0.19.1**.

---

## 1. Complete `Fuzz.Generic` API

| Function / Type | Signature | Purpose |
| --- | --- | --- |
| `Fuzz.Generic.Fuzzer a` | Opaque type | Derived fuzzer for type `a` |
| `Fuzz.Generic.toFuzzer` | `Fuzz.Generic.Fuzzer a -> Fuzz.Fuzzer a` | Convert to a standard `Fuzz.Fuzzer a` for `Test.fuzz` / `Test.fuzz2` / `Test.fuzz3` |
| `Fuzz.Generic.custom` | `Fuzz.Fuzzer a -> Fuzz.Generic.Fuzzer a` | Wrap any hand-crafted or constrained `Fuzz.Fuzzer a` (pass via `using [...]`) |

---

## 2. Supported Types

`derive Fuzz.Generic.Fuzzer MyType` automatically handles:
- **Primitives**: `Int`, `Float`, `String`, `Bool`, `Char`, `()`
- **Containers**: `Maybe a`, `List a`, `Array a`, `( a, b )`, `( a, b, c )`
- **Records**: any record (including deeply nested records)
- **Custom types (unions)**: nullary enums and payload-carrying custom types (0 to 5 arguments per variant), choosing uniformly across variants via `Fuzz.oneOf`

---

## 3. Worked Examples

### Example 1: Automatic JSON Round-Trip Property Tests

Verify that **every** generated `Meta`, `DocRef`, or `SqlDoc` (including arbitrary nested `Visibility`, `Principal`, `Access`, `Selector`, and `Maybe Table` values) round-trips losslessly through your JSON encoder and decoder across 100 random runs:

```elm
import Expect
import Fuzz.Generic as FuzzG
import Json.Decode as D
import Json.Encode as E
import Test exposing (Test, describe, fuzz)


jsonRoundTripTests : Test
jsonRoundTripTests =
    describe "JSON round-trips"
        [ fuzz (FuzzG.toFuzzer (derive FuzzG.Fuzzer Meta))
            "any Meta round-trips through JSON"
            (\meta ->
                E.encode 0 (Serialize.encodeMeta meta)
                    |> D.decodeString Serialize.metaDecoder
                    |> Expect.equal (Ok meta)
            )
        , fuzz (FuzzG.toFuzzer (derive FuzzG.Fuzzer DocRef))
            "any DocRef round-trips through JSON"
            (\ref ->
                E.encode 0 (Serialize.encodeDocRef ref)
                    |> D.decodeString Serialize.docRefDecoder
                    |> Expect.equal (Ok ref)
            )
        , fuzz (FuzzG.toFuzzer (derive FuzzG.Fuzzer SqlDoc))
            "any SqlDoc round-trips through JSON"
            (\doc ->
                E.encode 0 (Sql.encode doc)
                    |> D.decodeString Sql.decoder
                    |> Expect.equal (Ok doc)
            )
        ]
```

### Example 2: Algebraic Laws for `Default` + `Merge`

Prove that `emptyStyle` is a true identity for `mergeStyle` and that `mergeStyle` is associative across 100 random `CellStyle` values (including nested `Align` enums, booleans, class lists, and `Maybe` colors):

```elm
import Expect
import Fuzz.Generic as FuzzG
import Spreadsheet.Style as Style
import Test exposing (Test, describe, fuzz, fuzz3)


styleFuzzer : Fuzz.Fuzzer Style.CellStyle
styleFuzzer =
    FuzzG.toFuzzer (derive FuzzG.Fuzzer Style.CellStyle)


styleLawTests : Test
styleLawTests =
    describe "CellStyle monoid laws"
        [ fuzz styleFuzzer
            "emptyStyle is both left and right identity for mergeStyle"
            (\s ->
                Expect.equal ( s, s )
                    ( Style.mergeStyle Style.emptyStyle s
                    , Style.mergeStyle s Style.emptyStyle
                    )
            )
        , fuzz3 styleFuzzer styleFuzzer styleFuzzer
            "mergeStyle is associative"
            (\a b c ->
                Expect.equal
                    (Style.mergeStyle (Style.mergeStyle a b) c)
                    (Style.mergeStyle a (Style.mergeStyle b c))
            )
        ]
```

### Example 3: Exhaustive Invariant Checks on `Enum.Table`

Fuzz every variant of `UnitKind` and `BuildingKind` to guarantee positive stats and valid labels:

```elm
import Expect
import Fuzz.Generic as FuzzG
import RTS.Model exposing (..)
import Test exposing (Test, describe, fuzz)


tableInvariantTests : Test
tableInvariantTests =
    describe "RTS stat tables"
        [ fuzz (FuzzG.toFuzzer (derive FuzzG.Fuzzer UnitKind))
            "every UnitKind has positive stats"
            (\k ->
                Expect.equal True
                    (unitSpeed k > 0 && maxHp k > 0 && attackDamage k > 0 && unitPower k > 0)
            )
        , fuzz (FuzzG.toFuzzer (derive FuzzG.Fuzzer BuildingKind))
            "every BuildingKind has positive hp/power and non-empty label"
            (\k ->
                Expect.equal True
                    (buildingHp k > 0 && buildingPower k > 0 && not (String.isEmpty (buildingLabel k)))
            )
        ]
```

### Example 4: Constrained Domain Fuzzing with `using [...]`

Sometimes a domain record expects bounded integers (e.g. a port number in `1..65535`) or non-empty strings. Override just that field's type with `FuzzG.custom` inside `using [...]`:

```elm
import Expect
import Fuzz
import Fuzz.Generic as FuzzG
import Kv.Codec as Kv
import Test exposing (Test, fuzz)


type alias Endpoint =
    { host : String
    , port_ : Int
    , retries : Int
    }


positiveInt : FuzzG.Fuzzer Int
positiveInt =
    FuzzG.custom (Fuzz.intRange 1 65535)


safeToken : FuzzG.Fuzzer String
safeToken =
    FuzzG.custom (Fuzz.oneOfValues [ "localhost", "api.example.com", "10.0.0.1" ])


endpointFuzzer : Fuzz.Fuzzer Endpoint
endpointFuzzer =
    FuzzG.toFuzzer (derive FuzzG.Fuzzer Endpoint using [ safeToken, positiveInt ])


kvRoundTripTest : Test
kvRoundTripTest =
    fuzz endpointFuzzer "Endpoint round-trips through Kv.Codec" <|
        \ep ->
            ep
                |> Kv.format endpointCodec
                |> Kv.parse endpointCodec
                |> Expect.equal (Ok ep)
```

---

## Running Fuzz Tests

```bash
elm test --ext=generics test/MainTest.elm
```

If `elm.json` already contains `"extensions": ["generics"]`, `elm test test/MainTest.elm` works without passing `--ext=generics`.

---

## See Also

- [JSON Codecs & Builders](ext-json.md) — pair with `Fuzz.Generic` for instant round-trip tests.
- [Merging & Averaging](ext-merge.md) — pair with `Fuzz.Generic` to verify merge laws.
- [Key=Value Configs](ext-kv.md) — pair with `Fuzz.Generic` to verify config serialization.
