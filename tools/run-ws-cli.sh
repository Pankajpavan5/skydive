#!/bin/sh
# Compile and run the WebSocket CLI harness (the same client the app uses).
#   ./tools/run-ws-cli.sh ws://127.0.0.1:8790
set -eu
cd "$(dirname "$0")/.."
OUT=.tools/wscli
mkdir -p "$OUT"
JAR="$OUT/wscli.jar"
if [ ! -f "$JAR" ] || [ app/src/main/java/ai/freefall/android/net/WebSocket.kt -nt "$JAR" ] || [ tools/WsCli.kt -nt "$JAR" ]; then
    kotlinc app/src/main/java/ai/freefall/android/net/WebSocket.kt tools/WsCli.kt -include-runtime -d "$JAR" 2>/dev/null
fi
exec java -jar "$JAR" "$@"
