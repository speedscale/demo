#!/usr/bin/env bash
# Initializes a fresh single-node Couchbase Server and creates the demo buckets, scope and collections. Safe to
# rerun: every step skips what already exists.
set -euo pipefail

host="${COUCHBASE_HOST:-localhost}"
user="${COUCHBASE_USERNAME:-Administrator}"
pass="${COUCHBASE_PASSWORD:-password}"
buckets="${COUCHBASE_BUCKETS:-demo}"
scope="shop"
collections="customers carts sessions"

cli() {
	couchbase-cli "$@" -c "${host}:8091" -u "${user}" -p "${pass}"
}

until curl -sf -o /dev/null "http://${host}:8091/ui/index.html"; do
	echo "waiting for couchbase on ${host}:8091"
	sleep 2
done

if [ "$(curl -s -o /dev/null -w '%{http_code}' -u "${user}:${pass}" "http://${host}:8091/pools/default")" != 200 ]; then
	couchbase-cli cluster-init -c "${host}:8091" \
		--cluster-username "${user}" \
		--cluster-password "${pass}" \
		--cluster-name demo \
		--services data \
		--cluster-ramsize 1024
fi

for bucket in ${buckets}; do
	if ! cli bucket-list | grep -qx "${bucket}"; then
		cli bucket-create \
			--bucket "${bucket}" \
			--bucket-type couchbase \
			--storage-backend couchstore \
			--bucket-ramsize 100 \
			--bucket-replica 0 \
			--wait
	fi

	if ! cli collection-manage --bucket "${bucket}" --list-scopes | grep -qx "${scope}"; then
		cli collection-manage --bucket "${bucket}" --create-scope "${scope}"
	fi

	existing="$(cli collection-manage --bucket "${bucket}" --list-collections "${scope}")"
	for collection in ${collections}; do
		if ! grep -q -- "- ${collection}$" <<<"${existing}"; then
			cli collection-manage --bucket "${bucket}" --create-collection "${scope}.${collection}"
		fi
	done
done

echo "couchbase ready: buckets [${buckets}], scope ${scope}, collections [${collections}]"
