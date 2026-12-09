#!/usr/bin/env bash
# Sends one pass over every endpoint of a Couchbase demo app, error cases included, and checks each status. By
# default it goes through proxymock's inbound proxy on 4143, so both the API calls and the KV calls are recorded.
#
#   ./traffic.sh                             through proxymock
#   BASE_URL=http://localhost:8080 ./traffic.sh   straight at the app
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:4143}"
failures=0

# call METHOD PATH EXPECTED_STATUS [JSON_BODY] [HEADER]
call() {
  local method=$1 path=$2 want=$3 body=${4:-} header=${5:-}
  local args=(-s -o /dev/null -w '%{http_code}' -X "$method" "$BASE_URL$path")
  if [[ -n "$body" ]]; then
    args+=(-H 'Content-Type: application/json' -d "$body")
  fi
  if [[ -n "$header" ]]; then
    args+=(-H "$header")
  fi

  local got
  got=$(curl "${args[@]}" || true)
  if [[ "$got" == "$want" ]]; then
    printf 'ok   %-6s %-32s %s\n' "$method" "$path" "$got"
  else
    printf 'FAIL %-6s %-32s got %s, want %s\n' "$method" "$path" "$got" "$want"
    failures=$((failures + 1))
  fi
}

# header_value METHOD PATH NAME [JSON_BODY] prints one response header's value
header_value() {
  local method=$1 path=$2 name=$3 body=${4:-}
  local args=(-s -o /dev/null -D - -X "$method" "$BASE_URL$path")
  if [[ -n "$body" ]]; then
    args+=(-H 'Content-Type: application/json' -d "$body")
  fi
  curl "${args[@]}" | tr -d '\r' | awk -v name="$(tr '[:upper:]' '[:lower:]' <<<"$name")" -F': ' \
    'tolower($1) == name { print $2 }'
}

call GET /health 200

call GET /customers/1 200
call GET /customers/999 404
call GET /customers/1/contact 200

# The id comes from a KV counter, so read it back from the Location header.
location=$(header_value POST /customers Location '{"name":"Katherine Johnson","email":"katherine@example.com","tier":"silver"}')
if [[ "$location" =~ ^/customers/[0-9]+$ ]]; then
  printf 'ok   %-6s %-32s %s\n' POST /customers "$location"
else
  printf 'FAIL %-6s %-32s no Location header\n' POST /customers
  failures=$((failures + 1))
fi
call POST /customers 409 '{"id":1,"name":"Ada Lovelace","email":"ada@example.com","tier":"gold"}'
call POST /customers 400 '{"name":"No Email"}'

# Optimistic locking: a replace with the current CAS wins, a replace with the old one loses.
etag=$(header_value GET /customers/2 ETag)
call PUT /customers/2 200 '{"name":"Grace Hopper","email":"grace@example.com","tier":"gold"}' "If-Match: $etag"
call PUT /customers/2 412 '{"name":"Grace Hopper","email":"grace@example.com","tier":"bronze"}' "If-Match: $etag"
call PUT /customers/999 404 '{"name":"Nobody","email":"nobody@example.com","tier":"bronze"}'

call POST /customers/1/cart/items 200 '{"sku":"COUCH-001","qty":2}'
call POST /customers/1/cart/items 200 '{"sku":"PILLOW-042","qty":1}'
call POST /customers/999/cart/items 404 '{"sku":"COUCH-001","qty":1}'
call GET /customers/1/cart 200
call GET /customers/3/cart 200

call POST /customers/1/session 201
call GET /customers/1/session 200
call GET /customers/2/session 404

if [[ -n "$location" ]]; then
  call DELETE "$location" 204
fi
call DELETE /customers/999 404

if ((failures > 0)); then
  echo "$failures request(s) failed"
  exit 1
fi
