VERSION?=$(shell cat ../../VERSION 2>/dev/null || echo "1.4.3")
IMAGE?=gcr.io/speedscale-demos/couchbase-java
REGISTRY?=${IMAGE}:v${VERSION}
LATEST?=${IMAGE}:latest

.PHONY: build
build:
	@echo "Building couchbase-java"
	@mvn -B -q package

.PHONY: test
test:
	@echo "Compiling couchbase-java"
	@mvn -B -q compile

.PHONY: local
local: build
	@echo "Running couchbase-java locally"
	@java -jar target/couchbase-java.jar

.PHONY: traffic
traffic:
	@BASE_URL=http://localhost:8080 ../traffic.sh

.PHONY: docker-build
docker-build:
	@docker build --tag ${REGISTRY} --tag ${LATEST} .

.PHONY: docker-push
docker-push:
	@echo "Building and pushing multi-arch Docker image"
	@docker buildx build --push --platform linux/amd64,linux/arm64 --tag ${REGISTRY} --tag ${LATEST} .
