.PHONY: build backends run test

build:
	mkdir -p build
	javac --release 11 -d build server/src/main/java/speedscale/pos/*.java

backends: build
	java -cp build speedscale.pos.DemoBackends

run: build
	java -cp build speedscale.pos.PosDemo

test: build
	javac --release 11 -cp build -d build server/src/test/java/speedscale/pos/*.java
	java -Djava.awt.headless=true -cp build speedscale.pos.PosDemoTest
