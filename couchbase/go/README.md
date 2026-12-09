# Couchbase demo: Go

The Go member of the Couchbase demo apps, built on the Couchbase Go SDK,
[gocb](https://github.com/couchbase/gocb) v2.13.1.

Every endpoint uses key-value operations only, so the app talks to Couchbase on port 11210 and nothing else.

The API, the data model and the record and mock walkthrough live in [../README.md](../README.md).

## Run locally

Needs Go 1.27 and a Couchbase Server with the demo bucket, scope and collections already created.

```bash
make local     # go run .
make traffic   # ../traffic.sh against http://localhost:8080
```

On start the app waits for the bucket's KV service, seeds customers 1 to 3, then listens on `PORT`.

## Configuration

| Variable             | Default                 |
|----------------------|-------------------------|
| `COUCHBASE_CONNSTR`  | `couchbase://localhost` |
| `COUCHBASE_USERNAME` | `Administrator`         |
| `COUCHBASE_PASSWORD` | `password`              |
| `COUCHBASE_BUCKET`   | `demo`                  |
| `PORT`               | `8080`                  |

## proxymock

Follow [Record, mock and replay](../README.md#record-mock-and-replay-with-proxymock) and start this
app there with:

```bash
COUCHBASE_CONNSTR=couchbase://127.0.0.1 go run .
```

## Kubernetes

```bash
kubectl apply -f k8s/deployment.yaml
```

The Deployment expects the Couchbase StatefulSet from `../server` in the `couchbase-demo` namespace.
