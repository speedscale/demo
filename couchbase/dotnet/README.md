# Couchbase demo: .NET

The .NET member of the Couchbase demo apps. It uses CouchbaseNetClient 3.10.2 on .NET 8 and ASP.NET Core
minimal APIs. See [../README.md](../README.md) for the API, the data model and the record/mock walkthrough.

The SDK's app telemetry is turned off, since it reports over a WebSocket to the management port (8091). The
data service on 11210 is the only Couchbase port the app connects to.

## Run locally

Needs the .NET 8 SDK and a Couchbase Server with the `demo` bucket, `shop` scope and its collections.

```bash
make local      # dotnet run -c Release, listens on 8080
make traffic    # in a second terminal
```

| Variable             | Default                 |
|----------------------|-------------------------|
| `COUCHBASE_CONNSTR`  | `couchbase://localhost` |
| `COUCHBASE_USERNAME` | `Administrator`         |
| `COUCHBASE_PASSWORD` | `password`              |
| `COUCHBASE_BUCKET`   | `demo`                  |
| `PORT`               | `8080`                  |

## proxymock

Build once with `make build`, then follow
[Record, mock and replay](../README.md#record-mock-and-replay-with-proxymock) and start this app there with:

```bash
COUCHBASE_CONNSTR=couchbase://127.0.0.1 dotnet bin/Release/net8.0/CouchbaseDemo.dll
```
