VERSION?=$(shell cat ../../VERSION 2>/dev/null || echo "1.4.3")
IMAGE?=gcr.io/speedscale-demos/couchbase-node
REGISTRY?=${IMAGE}:v${VERSION}
LATEST?=${IMAGE}:latest

.PHONY: build
build:
	@echo "Building couchbase-node"
	@npm ci

.PHONY: test
test:
	@echo "Testing couchbase-node"
	@node --check index.js

.PHONY: local
local:
	@echo "Running couchbase-node locally"
	@npm start

.PHONY: traffic
traffic:
	@BASE_URL=http://localhost:8080 ../traffic.sh

.PHONY: docker-build
docker-build:
	@echo "Building Docker image"
	@docker build --tag ${REGISTRY} --tag ${LATEST} .

.PHONY: docker-push
docker-push:
	@echo "Building and pushing multi-arch Docker image"
	@docker buildx build --push --platform linux/amd64,linux/arm64 --tag ${REGISTRY} --tag ${LATEST} .
