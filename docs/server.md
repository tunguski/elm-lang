# Server-side Elm

`elm server <file.elm> [--port N] [--static DIR]` runs an Elm module as an HTTP server on the JVM interpreter. You can write two kinds of servers:

- **Stateless** — expose `handle : Request -> Response`, a pure function from each incoming request to a response.
- **Stateful** — expose `main : Program model`, a record combining an in-memory model, a request handler, and an optional timer tick that updates the model in the background.

Both use the bundled [`Server`](../src/main/elm/lib/Server.elm) module.

## Requests and responses

```elm
type alias Request =
    { method : String, path : String, query : List ( String, String ), body : String }

type alias Response =
    { status : Int, contentType : String, body : String }
```

Response builders cover the common content types, and two request helpers parse the path and query:

| Helper | Type | Purpose |
|---|---|---|
| `text` | `String -> Response` | `text/plain` body. |
| `html` | `String -> Response` | `text/html` body. |
| `json` | `String -> Response` | `application/json` body. |
| `css` | `String -> Response` | `text/css` body. |
| `javascript` | `String -> Response` | `application/javascript` body. |
| `notFound` | `Response` | A `404`. |
| `segments` | `Request -> List String` | Path split on `/`, empties dropped. |
| `param` | `String -> Request -> Maybe String` | Look up a query parameter. |

## A stateless server

The bundled [`SimpleServerShowcase.elm`](../src/main/elm/servers/SimpleServerShowcase.elm)
routes on the path segments and echoes query parameters:

```elm
module Main exposing (handle)

import Server exposing (..)

handle : Request -> Response
handle req =
    case segments req of
        [] ->
            html "<h1>Hello from Elm</h1>"

        [ "ping" ] ->
            text "pong"

        [ "greet" ] ->
            text ("Hello, " ++ Maybe.withDefault "world" (param "name" req) ++ "!")

        _ ->
            notFound
```

```sh
elm server SimpleServerShowcase --port 8080
curl localhost:8080/ping              # -> pong
curl 'localhost:8080/greet?name=Ada'  # -> Hello, Ada!
```

`SimpleServerShowcase` resolves to the bundled demo; you can also pass a path to your own file.

## A stateful server

A stateful program holds a model in memory, updates it on every request, and advances it on a timer
— so the page changes over time without any client action:

```elm
type alias Program model =
    { init : model
    , onRequest : Request -> model -> ( model, Response )
    , onTick : model -> model
    , tickMillis : Int
    }
```

Updates to the model run one at a time, so `onRequest` and `onTick` never race each other. The bundled [`LiveDashboard.elm`](../src/main/elm/servers/LiveDashboard.elm) shows a full stateful server: it keeps a time series in memory, adds a new random-walk point on every tick, and serves:

- `/` — an HTML page with an Elm-rendered layout,
- `/style.css` and `/app.js` — the stylesheet and a small script that polls and redraws an SVG chart,
- `/api/series` — the latest data points as JSON.

```sh
elm server LiveDashboard --port 8080
# open http://localhost:8080 — the chart updates automatically as the server ticks
```

## Serving static files

Pass `--static DIR` to serve static files (HTML, CSS, JS, JSON, SVG) from a folder *before* calling your Elm handler. Requests that try to escape the folder (`..`) are rejected. This lets one command serve both a compiled frontend and a dynamic API.
