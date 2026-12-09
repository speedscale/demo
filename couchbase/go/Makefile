VERSION?=$(shell cat ../../VERSION 2>/dev/null || echo "1.4.3")
IMAGE?=gcr.io/speedscale-demos/couchbase-go
REGISTRY?=${IMAGE}:v${VERSION}
LATEST?=${IMAGE}:latest

.PHONY: build
build:
	@echo "Building couchbase-go"
	@go build -o couchbase-go .

.PHONY: test
test:
	@echo "Testing couchbase-go"
	@go vet ./...
	@go build -o /dev/null ./...

.PHONY: local
local:
	@echo "Running couchbase-go locally"
	@go run .

.PHONY: traffic
traffic:
	@BASE_URL=http://localhost:8080 ../traffic.sh

.PHONY: docker-build
docker-build:
	@echo "Building ${REGISTRY}"
	@docker build --tag ${REGISTRY} --tag ${LATEST} .

.PHONY: docker-push
docker-push:
	@echo "Building and pushing multi-arch ${REGISTRY}"
	@docker buildx build --push --platform linux/amd64,linux/arm64 --tag ${REGISTRY} --tag ${LATEST} .
