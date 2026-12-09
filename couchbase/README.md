# Couchbase Demo Apps

Four small REST APIs, one per Couchbase SDK, that expose the same customer, cart and session API over the same
Couchbase data model.

| Directory            | SDK                                   |
|----------------------|---------------------------------------|
| [`go/`](go/)         | gocb v2 (Go)                          |
| [`java/`](java/)     | Couchbase Java SDK 3 (Spring Boot)    |
| [`dotnet/`](dotnet/) | CouchbaseNetClient 3 (ASP.NET Core)   |
| [`node/`](node/)     | Couchbase Node.js SDK 4 (Express)     |

They exist to exercise Speedscale's Couchbase support: capture, mocking and replay of the Data Service (KV)
protocol.

Every endpoint is built from key-value operations only, so each app talks to Couchbase on port 11210 and
nothing else. There is no SQL++, views, search or analytics traffic. SDK app telemetry, which opens a
WebSocket to the management port, is turned off in all four.

Each SDK directory's README covers building and running that app. This one covers what they share.

## What it sends to Couchbase

| KV operation                  | Endpoints                                         |
|-------------------------------|---------------------------------------------------|
| Get                           | `GET /customers/{id}`, `GET /customers/{id}/cart` |
| Insert (fails if it exists)   | `POST /customers`                                 |
| Upsert                        | start-up seed, `POST /customers/{id}/session`     |
| Replace with CAS              | `PUT /customers/{id}` with `If-Match`             |
| Remove                        | `DELETE /customers/{id}`                          |
| Exists                        | `GET /health`, cart and session writes            |
| Binary increment (counter)    | `POST /customers` without an `id`, start-up seed  |
| Sub-document lookup           | `GET /customers/{id}/contact`                     |
| Sub-document mutation         | `POST /customers/{id}/cart/items`                 |
| Get and touch (expiry)        | `GET /customers/{id}/session`                     |

The KV errors that come back are part of the demo too: document not found (404), document exists (409) and
CAS mismatch (412).

## Data model

Bucket `demo` by default (`COUCHBASE_BUCKET`), scope `shop`, three collections:

| Collection  | Key                     | Document                                                                 |
|-------------|-------------------------|--------------------------------------------------------------------------|
| `customers` | `customer::<id>`        | `{"id":1,"name":"...","email":"...","tier":"gold","phone":"..."}`        |
| `customers` | `customer::seq`         | binary counter, the last id handed out                                   |
| `carts`     | `cart::<customerId>`    | `{"customer_id":1,"items":[{"sku":"...","qty":2}],"item_count":2}`       |
| `sessions`  | `session::<customerId>` | `{"customer_id":1,"token":"sess-1"}`, expires after 30 minutes           |

`tier` is `gold`, `silver` or `bronze`, and defaults to `bronze`. `phone` is optional.

On every start each app upserts customers 1 to 3 and creates the counter at 3 if it is missing, so the seed
data is the same on every run. Carts and sessions are left alone.

## API

All apps listen on `PORT` (default 8080). Bodies are JSON, and every error is `{"error":"<message>"}`.

Customer responses carry the document's CAS as a quoted `ETag`. Send it back as `If-Match` on `PUT` to get
optimistic locking.

| Endpoint                          | Responses                                                              |
|-----------------------------------|------------------------------------------------------------------------|
| `GET /health`                     | 200, or 503 when Couchbase does not answer                             |
| `GET /customers/{id}`             | 200, 404                                                               |
| `POST /customers`                 | 201 with `Location`, 400, 409 when the body's `id` already exists      |
| `PUT /customers/{id}`             | 200, 400, 404, 412 when `If-Match` is stale                            |
| `DELETE /customers/{id}`          | 204, 404; also removes the customer's cart and session                 |
| `GET /customers/{id}/contact`     | 200 `{"email":"...","has_phone":true}`, 404                            |
| `POST /customers/{id}/cart/items` | 200 `{"customer_id":1,"item_count":3}`, 400, 404                       |
| `GET /customers/{id}/cart`        | 200; an empty cart when there is none                                  |
| `POST /customers/{id}/session`    | 201, 404                                                               |
| `GET /customers/{id}/session`     | 200, and pushes the expiry out another 30 minutes; 404 once it expired |

[`traffic.sh`](traffic.sh) sends one pass over every endpoint, the error cases included, and checks each
status. It exits non-zero if any of them is wrong.

```bash
BASE_URL=http://localhost:8080 ./traffic.sh
```

## Run with docker compose

Couchbase Server needs about 2 GB of memory, so give Docker Desktop at least 4 GB.

Start Couchbase and create the buckets, scope and collections:

```bash
docker compose up -d couchbase couchbase-init
```

The Couchbase console is at http://localhost:8091 (`Administrator` / `password`).

Then start one app, or all four. Each app gets its own bucket, so they don't overwrite each other's data:

```bash
docker compose --profile go up --build       # http://localhost:8081
docker compose --profile java up --build     # http://localhost:8082
docker compose --profile dotnet up --build   # http://localhost:8083
docker compose --profile node up --build     # http://localhost:8084
docker compose --profile all up --build
```

Stop everything with `docker compose --profile all down`.

## Record, mock and replay with proxymock

### Why proxymock has to listen on 11210

A Couchbase SDK only uses the address you give it to fetch the cluster map. The map lists the port of every
KV node, and the SDK then opens its connections to those ports. A single-node server lists its own address as
the address the SDK connected to, and 11210 as the KV port.

So if proxymock listens on, say, 21210 and the app connects there, the SDK reads the map through proxymock,
then connects straight to 11210 and bypasses it. To record everything, proxymock has to own 11210 and the
real server has to move somewhere else.

### Record

Restart Couchbase with its KV port published on 21210 instead of 11210:

```bash
COUCHBASE_KV_PORT=21210 docker compose up -d couchbase couchbase-init
```

Run every proxymock command from this directory, so recordings and the test config share the `proxymock/`
workspace here.

Start proxymock with a KV listener on 11210 that forwards to the real server:

```bash
proxymock record --map 11210=localhost:21210 --app-port 8080
```

In a second terminal, start one of the apps with `COUCHBASE_CONNSTR=couchbase://127.0.0.1`, as in its README.
proxymock's listener is IPv4 only, and the .NET SDK resolves `localhost` to `::1` first and never falls back.

Send traffic through proxymock's inbound proxy on 4143, so both the API calls and the KV calls are recorded:

```bash
./traffic.sh
```

Stop proxymock with Ctrl-C. The recording lands in `proxymock/recorded-<timestamp>/`.

### Mock

Stop Couchbase (`docker compose stop couchbase`), then serve the recorded KV responses instead:

```bash
proxymock mock --map 11210=localhost:21210 --test-config couchbase
```

Restart the app. It now runs against the mock with no database behind it.

The mock answers the SDK's handshake itself and rewrites the recorded cluster map, so the SDK stays on the
mock port. The Java SDK only logs in with SCRAM, which checks that the server knows the password, so the
[`couchbase`](proxymock/testconfigs/couchbase.json) test config gives the mock the demo credentials.

### Replay

With the app running against the mock, replay the recorded API traffic and compare the responses:

```bash
proxymock replay --test-against http://localhost:8080
```

## Kubernetes

[`kustomization.yaml`](kustomization.yaml) deploys everything into the `couchbase-demo` namespace: Couchbase
Server as a single-node StatefulSet, a Job that initializes it, and the four apps, each with its own bucket.

```bash
kubectl apply -k .
```

The init Job retries until Couchbase answers. An app whose bucket does not exist yet exits, and Kubernetes
restarts it until the Job has created the bucket.

Couchbase Server cannot run on a kernel with 16k pages, such as Asahi Linux: its bundled jemalloc refuses to
start the data service.
