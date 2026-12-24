# Key=Value Configs (`Kv.Codec`)

> Requires `"extensions": ["generics"]` in `elm.json` or `--ext=generics`. See [Extensions Overview](extensions.md).

`Kv.Codec` brings the same builder-style derivation as [JSON Codecs](ext-json.md) to plain `key=value` configuration text (`.properties`, `.env`, CLI config blocks, or inline comment headers like `/* @wizard:config k=v ... */`).

---

## 1. Quick Start

```elm
import Kv.Codec as Kv


type alias ServerConfig =
    { host : String
    , port_ : Int
    , debug : Bool
    , allowedOrigins : List String
    }


configCodec : Kv.CodecOf ServerConfig
configCodec =
    derive Kv.CodecOf ServerConfig
        |> Kv.toBuilder
        |> Kv.rename #port_ "port"
        |> Kv.optional #host "127.0.0.1"
        |> Kv.optional #debug False
        |> Kv.optional #allowedOrigins []
        |> Kv.build
```

`Kv.format configCodec cfg` produces:

```text
host=127.0.0.1
port=8080
debug=false
allowedOrigins=https://example.com,https://app.example.com
```

`Kv.parse configCodec text` parses it back into `Result String ServerConfig`.

---

## 2. Line Syntax & Parsing Rules

When `Kv.parse` reads input text:
- Blank lines are ignored.
- Lines starting with `#` or `--` (after trimming leading whitespace) are treated as comments and skipped.
- Each `key = value` line splits on the **first** `=`, so values may contain `=` (such as URLs or base64 strings).
- Both key and value are trimmed of surrounding whitespace.
- Unknown keys are ignored; missing required keys return `Err "Missing key: <name>"`.

---

## 3. Built-In Value Codecs & Builder API

### Primitive & Container Codecs

| Codec | Elm type | Format | Parse behavior |
| --- | --- | --- | --- |
| `Kv.string` | `String` | Raw string | Always `Ok s` |
| `Kv.int` | `Int` | `String.fromInt` | `String.toInt` (trimmed); `Err` if non-integer |
| `Kv.float` | `Float` | `String.fromFloat` | `String.toFloat` (trimmed); `Err` if non-float |
| `Kv.bool` | `Bool` | `"true"` / `"false"` | Accepts `"true"`, `"yes"`, `"1"` and `"false"`, `"no"`, `"0"` (case-insensitive) |
| `Kv.maybe c` | `Maybe a` | Empty string for `Nothing`, else `encode c v` | Blank string → `Ok Nothing`, else `Result.map Just (decode c s)` |
| `Kv.list c` | `List a` | Comma-separated (`a,b,c`) | Blank string → `Ok []`, else splits on `,` and trims each item |
| `Kv.custom enc dec` | Any `a` | Custom `a -> String` | Custom `String -> Result String a` |

### Running & Building

| Function | Signature | Purpose |
| --- | --- | --- |
| `Kv.toBuilder` | `CodecOf r -> BuilderOf r` | Open a derived record codec for field customization |
| `Kv.build` | `BuilderOf r -> CodecOf r` | Finalize a customized builder |
| `Kv.format` | `CodecOf r -> r -> String` | Format a record into newline-separated `key=value` lines |
| `Kv.parse` | `CodecOf r -> String -> Result String r` | Parse `key=value` text into `Result String r` |
| `Kv.encode` / `Kv.decode` | `Kv.Codec a -> a -> String` / `String -> Result String a` | Format or parse a single value |

### Builder Modifiers (All Checked via `#field`)

| Modifier | Signature | Behavior |
| --- | --- | --- |
| `Kv.rename` | `Field ... -> String -> Builder -> Builder` | Use a different external key name (great for Elm reserved words like `port_`, `type_`) |
| `Kv.optional` | `Field ... a -> a -> Builder -> Builder` | Use fallback value if the key is missing during `parse` |
| `Kv.omit` | `Field ... a -> a -> Builder -> Builder` | Skip during `format`, ignore during `parse`, and fill with fallback value |
| `Kv.withCodec` | `Field ... a -> Kv.Codec a -> Builder -> Builder` | Swap in a custom `Kv.Codec a` for this field |

---

## 4. Worked Examples

### Example 1: Reading an `.env` / `.properties` App Config File

```elm
import Kv.Codec as Kv


type alias AppConfig =
    { dbUrl : String
    , port_ : Int
    , workers : Int
    , tls : Bool
    , adminEmail : Maybe String
    , tags : List String
    , loadedAt : Int -- runtime-only field, omitted from config file
    }


appConfigCodec : Kv.CodecOf AppConfig
appConfigCodec =
    derive Kv.CodecOf AppConfig
        |> Kv.toBuilder
        |> Kv.rename #dbUrl "DB_URL"
        |> Kv.rename #port_ "PORT"
        |> Kv.rename #workers "WORKERS"
        |> Kv.rename #tls "TLS"
        |> Kv.rename #adminEmail "ADMIN_EMAIL"
        |> Kv.rename #tags "TAGS"
        |> Kv.optional #port_ 8080
        |> Kv.optional #workers 4
        |> Kv.optional #tls True
        |> Kv.optional #adminEmail Nothing
        |> Kv.optional #tags []
        |> Kv.omit #loadedAt 0
        |> Kv.build
```

Parses:

```text
# Production settings
DB_URL = jdbc:h2:file:./app
PORT = 9000
TLS = yes
TAGS = web, api, prod
```

### Example 2: Single-Line CSS Comment Header (`/* @wizard:config k=v ... */`)

Store structured wizard settings inside a single-line comment in a user-editable CSS file by converting spaces ↔ newlines around `Kv.parse` and `Kv.format`:

```elm
import Kv.Codec as Kv


type alias Settings =
    { corners : String
    , spacing : String
    , palette : String
    , custom : Bool
    , font : Int
    }


defaults : Settings
defaults =
    { corners = "medium"
    , spacing = "medium"
    , palette = "default"
    , custom = False
    , font = 16
    }


onOffCodec : Kv.Codec Bool
onOffCodec =
    Kv.custom
        (\b ->
            if b then
                "on"

            else
                "off"
        )
        (\s -> Ok (String.trim s == "on"))


settingsCodec : Kv.CodecOf Settings
settingsCodec =
    derive Kv.CodecOf Settings
        |> Kv.toBuilder
        |> Kv.optional #corners defaults.corners
        |> Kv.optional #spacing defaults.spacing
        |> Kv.optional #palette defaults.palette
        |> Kv.optional #custom defaults.custom
        |> Kv.withCodec #custom onOffCodec
        |> Kv.optional #font defaults.font
        |> Kv.build


writeHeader : Settings -> String
writeHeader s =
    "/* @wizard:config "
        ++ String.join " " (String.lines (Kv.format settingsCodec s))
        ++ " */"


readHeader : String -> Settings
readHeader commentBody =
    commentBody
        |> String.words
        |> String.join "\n"
        |> Kv.parse settingsCodec
        |> Result.withDefault defaults
```

### Example 3: Custom Enum Field via `using [...]`

Combine `Enum` and `Kv.Codec` cleanly by passing a `Kv.Codec LogLevel` in `using [...]`:

```elm
import Enum
import Kv.Codec as Kv


type LogLevel
    = Debug
    | Info
    | Warn
    | Error


levelEnum : Enum.Enum LogLevel
levelEnum =
    derive Enum.Enum LogLevel


levelCodec : Kv.Codec LogLevel
levelCodec =
    Kv.custom
        (Enum.toString levelEnum >> String.toLower)
        (\s ->
            Enum.fromStringLower levelEnum s
                |> Result.fromMaybe ("Unknown log level: " ++ s)
        )


type alias LogConfig =
    { level : LogLevel
    , json : Bool
    }


logConfigCodec : Kv.CodecOf LogConfig
logConfigCodec =
    derive Kv.CodecOf LogConfig using [ levelCodec ]
```

---

## See Also

- [JSON Codecs & Builders](ext-json.md) — full JSON object & tagged-union codecs.
- [Record Defaults](ext-defaults.md) — derive baseline defaults for `Kv.optional`.
- [Generic Test Fuzzers](ext-fuzz.md) — property-test `Kv.format` → `Kv.parse` round-trips.
