#!/usr/bin/env bash
# Run from the repository root after Gradle has downloaded Gson. Requires JDK 25.
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
sim=src/main/java/com/semiconductor/sim
gson=${GSON_JAR:-$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/com.google.code.gson/gson" -name 'gson-*.jar' | sort -V | tail -1)}
test -f "$gson" || { echo 'Set GSON_JAR or run ./gradlew test first' >&2; exit 1; }
echo "Using $gson"
# Compile the driver once against the newest API. Keep the simulator out of its directory.
javac -cp "$gson" -d "$tmp/current" "$sim"/*.java
javac -cp "$tmp/current:$gson" -d "$tmp/driver" src/test/java/com/semiconductor/CircuitBenchmark.java
revisions=(09c0fc2 c6d914f 72b6892 2ad3faa 7e58f24 current)
for rev in "${revisions[@]}"; do
    if [[ $rev != current ]]; then
        mkdir -p "$tmp/$rev"
        git archive "$rev" "$sim" | tar -x -C "$tmp/$rev"
        javac -cp "$gson" -d "$tmp/$rev" "$tmp/$rev/$sim"/*.java
    fi
done
run_benchmark() {
    local rev=$1 backend=$2
    shift 2
    echo "$rev $backend"
    java --enable-native-access=ALL-UNNAMED "$@" -cp "$tmp/$rev:$tmp/driver:$gson:src/test/resources" com.semiconductor.CircuitBenchmark
}
for ((round=0; round<${ROUNDS:-1}; round++)); do
    for rev in "${revisions[@]}"; do
        case "$rev" in
            09c0fc2) run_benchmark "$rev" interpreter -Dbenchmark.interpret=true -Dbenchmark.noDisplay=true ;;
            c6d914f|72b6892) run_benchmark "$rev" interpreter -Dbenchmark.interpret=true -Dbenchmark.callback=true ;;
            2ad3faa) run_benchmark "$rev" jvm -Dbenchmark.callback=true ;;
            *)
                run_benchmark "$rev" jvm
                run_benchmark "$rev" native -Dsemiconductor.aot=true
                ;;
        esac
    done
done
