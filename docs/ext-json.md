# JSON Codecs & Builders (`Json.Codec`, `Json.Builder`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`Json.Codec` and `Json.Builder` generate **matching JSON encoders and decoders** for records and custom types. You can rename keys, set defaults, omit fields, or customize union formats without writing `Json.Decode` and `Json.Encode` by hand.

---

## 1. Quick Start

```elm
import Json.Builder as JB
import Json.Codec as JC
import Json.Decode as D
import Json.Encode as E


type alias User =
    { id : Int
    , name : String
    , email : Maybe String
    }


userCodec : JC.CodecOf User
userCodec =
    derive JC.CodecOf User


-- Encode to Json.Encode.Value or compact/indented String
encodeUser : User -> E.Value
encodeUser =
    JB.encode userCodec


toJson : User -> String
toJson =
    JB.encodeString 0 userCodec


-- Decode with Json.Decode.Decoder or directly from String
userDecoder : D.Decoder User
userDecoder =
    JB.decoder userCodec


fromJson : String -> Result D.Error User
fromJson =
    JB.decodeString userCodec
```

For `{ id = 1, name = "Ada", email = Just "ada@example.com" }`, `toJson` produces:

```json
{"id":1,"name":"Ada","email":"ada@example.com"}
```

---

## 2. `CodecOf r` vs `Codec a` (and One-Way Codecs)

| Type | Derived with | When to use |
| --- | --- | --- |
| `JC.CodecOf MyRecord` | `derive JC.CodecOf MyRecord` | Records you want to customize with `Json.Builder` (`JB.toBuilder`, `JB.rename`, `JB.optional`, ...) |
| `JC.Codec MyType` | `derive JC.Codec MyType` | Custom types (unions), recursive types, primitives, containers, or passing into `using [...]` |
| `JC.EncoderOf MyRecord` | `derive JC.EncoderOf MyRecord` | Encode-only records (e.g. a record containing a field that only needs encoding) |
| `JC.DecoderOf MyRecord` | `derive JC.DecoderOf MyRecord` | Decode-only records (e.g. incoming API payloads you never serialize back) |

Convert any `JC.CodecOf r` to a plain `JC.Codec r` with `JB.toCodec` (or `JC.toCodec`) whenever you need to pass it to `JC.list`, `JC.stringDict`, or another type's `using [...]` list.

---

## 3. Built-In Primitive & Container Codecs (`Json.Codec`)

All standard types work automatically inside `derive`, and are also available as functions in `Json.Codec`:

| Codec | Elm type | JSON wire format |
| --- | --- | --- |
| `JC.int` | `Int` | JSON integer (`42`) |
| `JC.float` | `Float` | JSON number (`3.14`) |
| `JC.string` | `String` | JSON string (`"hi"`) |
| `JC.bool` | `Bool` | JSON boolean (`true` / `false`) |
| `JC.char` | `Char` | 1-character JSON string (`"a"`) |
| `JC.unit` | `()` | `null` |
| `JC.value` | `Json.Encode.Value` | Pass-through raw JSON value |
| `JC.list c` | `List a` | JSON array (`[...]`) |
| `JC.array c` | `Array a` | JSON array (`[...]`) |
| `JC.set c` | `Set comparable` | JSON array (`[...]`) |
| `JC.maybe c` | `Maybe a` | Value or `null` (use `JB.omitNothing` on record fields to omit keys instead of `null`) |
| `JC.result ec oc` | `Result e a` | `{"Ok": a}` or `{"Err": e}` |
| `JC.dict kc vc` | `Dict k v` | Array of `[k, v]` pairs (works for any key type `k`) |
| `JC.stringDict vc` | `Dict String v` | JSON object `{"key": v, ...}` |
| `JC.intDict vc` | `Dict Int v` | JSON object with stringified int keys `{"0": v, "42": v}` |
| `JC.tuple2 a b` | `( a, b )` | 2-element JSON array `[a, b]` |
| `JC.tuple3 a b c` | `( a, b, c )` | 3-element JSON array `[a, b, c]` |

### Combinators in `Json.Codec`

| Function | Signature | Purpose |
| --- | --- | --- |
| `JC.custom` | `(a -> E.Value) -> D.Decoder a -> Codec a` | Wrap any hand-written encoder and decoder |
| `JC.bimap` | `(b -> a) -> (a -> b) -> Codec a -> Codec b` | Adapt a codec with a two-way conversion (such as an opaque ID wrapper) |
| `JC.andThenMap` | `(b -> a) -> (a -> Result String b) -> Codec a -> Codec b` | Adapt a codec with validation that can return an error during decode |
| `JC.lazy` | `(() -> Codec a) -> Codec a` | Delay evaluation for mutually recursive codecs |
| `JC.encode` / `JC.encodeString` | `Codec a -> a -> E.Value` / `Int -> Codec a -> a -> String` | Encode a value to JSON |
| `JC.decoder` / `JC.decodeString` / `JC.decodeValue` | `Codec a -> D.Decoder a` / `String -> Result D.Error a` | Decode JSON back to an Elm value |

---

## 4. Complete `Json.Builder` Reference

Turn any `JC.CodecOf r` into a builder with `JB.toBuilder`, apply any combination of field modifiers (each checked at compile time via `#field`), and finalize with `JB.build`.

### Running & Converting

- `JB.toBuilder : RecordCodec r fields -> RecordBuilder r fields`
- `JB.build : RecordBuilder r fields -> RecordCodec r fields`
- `JB.toCodec : RecordCodec r fields -> JC.Codec r`
- `JB.encode : RecordCodec r fields -> r -> E.Value`
- `JB.encodeString : Int -> RecordCodec r fields -> r -> String`
- `JB.decoder : RecordCodec r fields -> D.Decoder r`
- `JB.decodeString : RecordCodec r fields -> String -> Result D.Error r`
- `JB.decodeValue : RecordCodec r fields -> E.Value -> Result D.Error r`

### Key Mapping & Backwards Compatibility

| Modifier | Signature | Behavior |
| --- | --- | --- |
| `JB.rename` | `Field ... -> String -> Builder -> Builder` | Encode and decode this field under a different JSON key (e.g. `snake_case`) |
| `JB.fallbackKey` | `Field ... -> String -> Builder -> Builder` | When decoding, if the primary key is missing, try this legacy key too (repeatable for multiple old names!) |

### Defaults & Omission

| Modifier | Signature | Behavior |
| --- | --- | --- |
| `JB.optional` | `Field ... a -> a -> Builder -> Builder` | Always encodes; if missing on decode, fills in the fallback value |
| `JB.omit` | `Field ... a -> a -> Builder -> Builder` | Never encodes and ignores JSON on decode, always populating the fallback value (great for transient UI fields) |
| `JB.omitEncode` | `Field ... a -> Builder -> Builder` | Skips encoding this field, but still decodes it from JSON |
| `JB.omitWhen` | `Field ... a -> (a -> Bool) -> Builder -> Builder` | Skips encoding this field whenever `pred value` is `True` (e.g. `List.isEmpty`, `String.isEmpty`, `== 0`) |
| `JB.omitNothing` | `Field ... (Maybe a) -> Builder -> Builder` | Skips encoding when `Nothing`; on decode, treats missing or `null` key as `Nothing` |
| `JB.include` | `Field ... a -> Builder -> Builder` | Re-enables a previously omitted field on a derived/copied builder |

### Replacing Codecs, Getters & Setters

| Modifier | Signature | Behavior |
| --- | --- | --- |
| `JB.withCodec` | `Field ... a -> JC.Codec a -> Builder -> Builder` | Replace both encoder and decoder for this field |
| `JB.withEncoder` | `Field ... a -> (a -> E.Value) -> Builder -> Builder` | Replace only the encoder for this field |
| `JB.withDecoder` | `Field ... a -> D.Decoder a -> Builder -> Builder` | Replace only the decoder for this field |
| `JB.withGetter` | `Field ... a -> (r -> a) -> Builder -> Builder` | Compute the encoded value from the whole record `r` |
| `JB.withSetter` | `Field ... a -> (a -> r -> r) -> Builder -> Builder` | Custom setter applied after decoding (can update multiple fields or invariants) |
| `JB.mapGetter` | `Field ... a -> (a -> a) -> Builder -> Builder` | Transform the field's value right before encoding |
| `JB.mapSetter` | `Field ... a -> (a -> a) -> Builder -> Builder` | Transform the decoded value right before storing (e.g. `String.trim`) |

### Extra Envelope Fields & Low-Level Escape Hatches

| Modifier | Signature | Behavior |
| --- | --- | --- |
| `JB.extraEncode` | `String -> (r -> E.Value) -> Builder -> Builder` | Emit an extra JSON key not stored on `r` (e.g. `"version": 1`) |
| `JB.extraDecode` | `String -> D.Decoder a -> (a -> r -> r) -> Builder -> Builder` | Optionally read an extra JSON key and patch the decoded record |
| `JB.modify` | `Field ... -> (FieldCodec r a -> FieldCodec r a) -> Builder -> Builder` | Directly modify a field's `FieldCodec` record |
| `JB.updateFields` | `(fields -> fields) -> Builder -> Builder` | Bulk-update the `fields` record |

---

## 5. Custom Types & `UnionConfig` Options

Calling `derive JC.Codec MyUnion` automatically handles custom types with 0 to 8 arguments per variant, including **self-recursive** unions.

By default, custom types encode using `JC.defaultUnionConfig`:

```elm
type alias UnionConfig =
    { tagField : String             -- default: "$tag"
    , argsField : String            -- default: "$args"
    , nullaryAsString : Bool        -- default: False
    , renameTag : String -> String  -- default: identity
    , unwrapNewtype : Bool          -- default: False
    , flattenRecordPayload : Bool   -- default: False
    }
```

Use `JC.withUnionConfig (\cfg -> { cfg | ... })` to match almost any wire protocol:

### Option Comparison on a Sample Union

Given:

```elm
type Control
    = NumberBox
    | Slider { min : Float, max : Float, step : Float }
    | Choice String (List String)
```

1. **Default config** (`JC.defaultUnionConfig`):
   - `NumberBox` encodes as `{"$tag":"NumberBox","$args":[]}`
   - `Slider { min = 0, max = 10, step = 1 }` encodes as `{"$tag":"Slider","$args":[{"min":0,"max":10,"step":1}]}`
   - `Choice "x" ["a","b"]` encodes as `{"$tag":"Choice","$args":["x",["a","b"]]}`

2. **Clean lowercase strings for nullary variants + custom tag name**:
   ```elm
   controlCodec : JC.Codec Control
   controlCodec =
       derive JC.Codec Control
           |> JC.withUnionConfig
               (\c ->
                   { c
                       | tagField = "type"
                       , argsField = "value"
                       , nullaryAsString = True
                       , renameTag = String.toLower
                   }
               )
   ```
   - `NumberBox` encodes as `"numberbox"`
   - `Choice "x" ["a","b"]` encodes as `{"type":"choice","value":["x",["a","b"]]}`

3. **Internally-tagged flat objects (`flattenRecordPayload = True`)**:
   ```elm
   flatControlCodec : JC.Codec Control
   flatControlCodec =
       derive JC.Codec Control
           |> JC.withUnionConfig
               (\c ->
                   { c
                       | tagField = "t"
                       , renameTag = String.toLower
                       , flattenRecordPayload = True
                   }
               )
   ```
   - `NumberBox` encodes as `{"t":"numberbox"}`
   - `Slider { min = 0, max = 10, step = 1 }` encodes as `{"t":"slider","min":0,"max":10,"step":1}`

4. **Transparent single-constructor wrappers (`unwrapNewtype = True`)**:
   In Elm, recursive records must be wrapped in a 1-variant custom type (like `type Comment = Comment { id : Int, body : String, replies : List Comment }`). With `unwrapNewtype = True`, the wrapper constructor disappears completely from JSON!
   ```elm
   commentCodec : JC.Codec Comment
   commentCodec =
       derive JC.Codec Comment
           |> JC.withUnionConfig (\c -> { c | unwrapNewtype = True })
   ```
   - `Comment { id = 1, body = "Hi", replies = [] }` encodes directly as:
     ```json
     {"id":1,"body":"Hi","replies":[]}
     ```

---

## 6. Worked Examples

### Example 1: Real-World API Model with Renames, Legacy Keys, Defaults & Trimming

```elm
import Json.Builder as JB
import Json.Codec as JC


type alias Account =
    { id : String
    , displayName : String
    , role : String
    , bio : Maybe String
    , loginCount : Int
    , dirty : Bool -- transient UI state, never sent over the wire
    }


accountCodec : JC.CodecOf Account
accountCodec =
    derive JC.CodecOf Account
        |> JB.toBuilder
        |> JB.rename #displayName "display_name"
        |> JB.fallbackKey #displayName "fullName"
        |> JB.fallbackKey #displayName "name"
        |> JB.mapSetter #displayName String.trim
        |> JB.optional #role "member"
        |> JB.omitNothing #bio
        |> JB.omitWhen #loginCount (\n -> n == 0)
        |> JB.optional #loginCount 0
        |> JB.omit #dirty False
        |> JB.build
```

- Encodes `{ id = "u1", displayName = "Ada", role = "admin", bio = Nothing, loginCount = 0, dirty = True }` as:
  ```json
  {"id":"u1","display_name":"Ada","role":"admin"}
  ```
- Decodes legacy JSON `{"id":"u1","fullName":"  Ada  "}` cleanly into `{ id = "u1", displayName = "Ada", role = "member", bio = Nothing, loginCount = 0, dirty = False }`.

### Example 2: Versioned Document Envelope with Parameterized Type

```elm
import Dict exposing (Dict)
import Json.Builder as JB
import Json.Codec as JC
import Json.Encode as E


type alias Stored doc =
    { meta : Meta
    , doc : doc
    , comments : Dict String (List Comment)
    }


storedCodec : JC.Codec doc -> JC.CodecOf (Stored doc)
storedCodec docCodec =
    (derive JC.CodecOf (Stored doc)
        using
            [ JB.toCodec metaCodec
            , docCodec
            , JC.stringDict (JC.list commentCodec)
            ]
    )
        |> JB.toBuilder
        |> JB.extraEncode "version" (\_ -> E.int 1)
        |> JB.optional #comments Dict.empty
        |> JB.build
```

### Example 3: Integer-Keyed Dictionaries & Sets (Game State Persistence)

```elm
import Dict exposing (Dict)
import Json.Builder as JB
import Json.Codec as JC
import Set exposing (Set)


type alias BoardState =
    { givens : Dict Int Int
    , entries : Dict Int Int
    , marks : Dict Int (Set Int)
    , startedAt : Maybe Int
    }


boardCodec : JC.CodecOf BoardState
boardCodec =
    (derive JC.CodecOf BoardState
        using
            [ JC.intDict JC.int
            , JC.intDict (JC.set JC.int)
            ]
    )
        |> JB.toBuilder
        |> JB.optional #givens Dict.empty
        |> JB.optional #entries Dict.empty
        |> JB.optional #marks Dict.empty
        |> JB.omitNothing #startedAt
        |> JB.build
```

### Example 4: Validated Opaque ID with `JC.andThenMap`

```elm
import Json.Codec as JC


type Email
    = Email String


emailCodec : JC.Codec Email
emailCodec =
    JC.string
        |> JC.andThenMap
            (\(Email s) -> s)
            (\raw ->
                let
                    s =
                        String.trim raw
                in
                if String.contains "@" s then
                    Ok (Email s)

                else
                    Err ("Invalid email address: " ++ raw)
            )
```

Pass `emailCodec` via `using [ emailCodec ]` in any record codec that holds an `Email` field.

---

## See Also

- [Fields & Variants](ext-fields.md) — `#field` lenses used by every `Json.Builder` modifier.
- [Generic Test Fuzzers](ext-fuzz.md) — fuzz-test your derived JSON codecs for round-trip fidelity in 5 lines.
- [Key=Value Configs](ext-kv.md) — the same builder pattern for `key=value` text config files.
