#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jar="${1:-$root/target/makerchecker-0.0.1-SNAPSHOT.jar}"
if [ ! -f "$jar" ]; then
  printf '%s\n' 'Build the executable application JAR with ./mvnw -DskipTests package first.' >&2
  exit 1
fi

scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT
unzip -q "$jar" 'BOOT-INF/lib/ojdbc17-*.jar' 'BOOT-INF/lib/spring-security-crypto-*.jar' -d "$scratch"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" --class-path "$scratch/BOOT-INF/lib/*" "$root/db/InitializeDemoCredentials.java"
