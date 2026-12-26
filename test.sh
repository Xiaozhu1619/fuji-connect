#!/usr/bin/env bash
# Runs the protocol core end-to-end on a normal JVM against a simulated Fuji camera (no Android needed).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
rm -rf build/core-classes build/test-classes
mkdir -p build/core-classes build/test-classes
javac -encoding UTF-8 -d build/core-classes $(find app/src/main/java/com/fujisuper/transfer/core -name "*.java")
javac -encoding UTF-8 -cp build/core-classes -d build/test-classes tools/FakeCamera.java tools/CoreSelfTest.java tools/FakeBleGatt.java tools/BleSelfTest.java
java -cp "build/core-classes;build/test-classes" com.fujisuper.transfer.core.CoreSelfTest
java -cp "build/core-classes;build/test-classes" com.fujisuper.transfer.core.BleSelfTest
javac -encoding UTF-8 -cp build/core-classes -d build/test-classes tools/ModelSelfTest.java
java -cp "build/core-classes;build/test-classes" com.fujisuper.transfer.core.ModelSelfTest
javac -encoding UTF-8 -d build/test-classes app/src/main/java/com/fujisuper/transfer/app/StageMapper.java
javac -encoding UTF-8 -cp build/test-classes -d build/test-classes tools/StageMapSelfTest.java
java -cp "build/test-classes" com.fujisuper.transfer.app.StageMapSelfTest
