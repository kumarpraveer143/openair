#!/bin/sh
# Builds and tests the core on any computer with Java 17+ and Python 3.
set -e
cd "$(dirname "$0")/../.."
out=$(mktemp -d)
javac --release 8 -Xlint:-options -d "$out/core" $(find core/src -name '*.java')
javac -cp "$out/core" -d "$out/test" core/test/Tests.java
java -cp "$out/core:$out/test" Tests "$@"
