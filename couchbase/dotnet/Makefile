VERSION?=$(shell cat ../../VERSION 2>/dev/null || echo "1.4.3")
IMAGE?=gcr.io/speedscale-demos/couchbase-dotnet
REGISTRY?=${IMAGE}:v${VERSION}
LATEST?=${IMAGE}:latest

.PHONY: build
build:
	@echo "Building couchbase-dotnet"
	@dotnet build -c Release

.PHONY: test
test:
	@echo "Testing couchbase-dotnet"
	@dotnet build -c Release -warnaserror

.PHONY: local
local:
	@echo "Running couchbase-dotnet locally"
	@dotnet run -c Release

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
