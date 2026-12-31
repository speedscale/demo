# Refresh WireMock stubs and keep a handwritten error case

An inventory API changed its response. One product disappeared from the test data. You also have a 503 case that never occurs in either recording. Can you update the WireMock fixtures without editing each response or losing that error case?

This exercise uses two synthetic proxymock recordings from a local HTTP service. The service can stay offline. WireMock serves the responses. The only file you replace is `stubs/mappings/generated.json`. The separate handwritten mapping matches a different query.

## Run it

You need [proxymock](https://speedscale.com/proxymock/), Java 17 and the [WireMock standalone JAR](https://repo.maven.apache.org/maven2/org/wiremock/wiremock-standalone/3.13.3/wiremock-standalone-3.13.3.jar). Tested with proxymock v2.5.1695 and WireMock 3.13.3. No API key was used. Set `JAR` to the local path of your download.

In terminal 1, start in `wiremock-export-demo/refresh` in this repository.

```sh
JAR="$HOME/Downloads/wiremock-standalone-3.13.3.jar"
refresh_inventory() {
  proxymock export wiremock --in "$1" --out next.json &&
  mv next.json stubs/mappings/generated.json &&
  java -jar "$JAR" --bind-address 127.0.0.1 --port 19689 --root-dir stubs --disable-banner
}
refresh_inventory before
```

In terminal 2, run these checks when WireMock is ready.

```sh
for sku in A OLD ERROR NOPE; do
  printf '%s ' "$sku"
  curl -sS -o /dev/null -w '%{http_code}\n' "http://127.0.0.1:19689/inventory?sku=$sku"
done
curl -sS 'http://127.0.0.1:19689/inventory?sku=A'
printf '\n'
```

In terminal 1, stop WireMock with Ctrl+C. Run the next command in the same shell, then repeat the checks in terminal 2.

```sh
refresh_inventory after
```

| SKU | Before | After |
| --- | --- | --- |
| A | 200, `{"available": 8}` | 200, `{"available": 3}` |
| OLD | 200 | 404 |
| ERROR | 503 | 503 |
| NOPE | 404 | 404 |

Stop WireMock with Ctrl+C.

## What this proves

The second recording is the complete desired set for this example. If you keep both exports in the mappings directory, WireMock can still serve OLD. Replacing the generated file removes OLD. The handwritten 503 stays in its own file.

A missing request in a recording can also mean incomplete test coverage. Check which cases disappear before you replace a real fixture. Keep manual cases in separate files and check for overlapping matchers. A new capture can change IDs, transaction metadata and dates even when the response body stays the same.

This example covers GET requests matched by path and query. It does not test overlapping rules, request bodies, templates or stateful scenarios. You choose when to record and regenerate. There is no automatic drift detection or merge.

[WireMock's recorder](https://wiremock.org/docs/record-playback/) can generate stubs when it sees the traffic directly. Use the [proxymock exporter](https://docs.speedscale.com/guides/integrations/export/wiremock/) when you already have a saved proxymock recording.
