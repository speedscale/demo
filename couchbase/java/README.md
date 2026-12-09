# Couchbase demo: Java

The Java member of the Couchbase demo apps. The API, the data model, and the proxymock record/mock walkthrough
live in [../README.md](../README.md).

- Couchbase Java SDK `com.couchbase.client:java-client` 3.13.2
- Spring Boot 3.5.16, Java 17

## What the pieces do

- **Maven** (`pom.xml`) is the build tool. It downloads dependencies, compiles, and packages one runnable jar,
  `target/couchbase-java.jar`.
- **Spring Boot** starts an HTTP server (Tomcat) inside that jar. It also creates the app's objects and passes
  each one whatever its constructor asks for, which is how the controllers get the Couchbase connection.
- **Spring MVC** (`spring-boot-starter-web`) routes HTTP requests to methods. `@GetMapping("/{id}")` on a
  method in a class marked `@RequestMapping("/customers")` means "call this for `GET /customers/{id}`".
- **Jackson** encodes and decodes JSON. One configured instance handles both HTTP bodies and the documents
  stored in Couchbase, so field names (snake_case) and order match on both sides.
- **The Couchbase Java SDK** speaks the binary KV protocol to port 11210 over its own sockets.

Source files, under `src/main/java/speedscale/couchbase/`:

- `Couchbase.java` connects, waits for KV, seeds the customers, and hands out the three collections. Spring
  builds it before the HTTP port opens.
- `CustomerController.java`, `CartController.java`, `SessionController.java`, `HealthController.java` hold the
  routes.
- `ErrorHandler.java` turns exceptions into `{"error":"..."}` responses, including the SDK's not-found,
  exists, and CAS mismatch errors.
- `Customer.java`, `Cart.java`, `Session.java` are the stored documents.

## Staying on port 11210

Two SDK features would otherwise reach the management port, 8091:

- `Bucket.waitUntilReady` always sends `GET /pools/default/buckets/<bucket>` to 8091, even when told to wait
  for KV only. The app calls `Cluster.waitUntilReady` instead and gives the seed writes the same 30s timeout.
- App telemetry reports over a WebSocket to 8091 whenever the server enables it. The app turns it off.

## Running locally

Needs JDK 17 or newer, Maven, and a Couchbase Server with the demo bucket, scope and collections (see
[../README.md](../README.md)).

```bash
make build    # mvn package
make local    # java -jar target/couchbase-java.jar
make traffic  # ../traffic.sh against localhost:8080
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
COUCHBASE_CONNSTR=couchbase://127.0.0.1 java -jar target/couchbase-java.jar
```
