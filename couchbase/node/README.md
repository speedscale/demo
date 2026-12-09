# Couchbase demo: Node

Express 5 app on the Couchbase Node.js SDK 4.8.0 that serves the shared Couchbase demo API using key-value
operations only. The API, data model, and record/mock walkthrough live in [../README.md](../README.md).

## Run locally

Requires Node 20.17+ or 22.9+ and a Couchbase Server reachable on port 11210 with the `shop` scope and its
`customers`, `carts`, and `sessions` collections.

```bash
npm ci          # or: make build
npm start       # or: make local
make traffic    # in a second terminal, sends ../traffic.sh at localhost:8080
```

## Configuration

| Variable             | Default                 |
|----------------------|-------------------------|
| `COUCHBASE_CONNSTR`  | `couchbase://localhost` |
| `COUCHBASE_USERNAME` | `Administrator`         |
| `COUCHBASE_PASSWORD` | `password`              |
| `COUCHBASE_BUCKET`   | `demo`                  |
| `PORT`               | `8080`                  |

The SDK's application telemetry is turned off because it opens a websocket to the management port (8091), so
all Couchbase traffic stays on 11210.

## proxymock

Follow [Record, mock and replay](../README.md#record-mock-and-replay-with-proxymock) and start this
app there with:

```bash
COUCHBASE_CONNSTR=couchbase://127.0.0.1 node index.js
```
