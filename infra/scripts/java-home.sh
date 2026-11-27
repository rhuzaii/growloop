#!/usr/bin/env bash
# Prints a JDK 21 home (ADR-014). Order: $JAVA_HOME if it is 21, macOS java_home, Homebrew openjdk@21, `java` on PATH.
set -uo pipefail
is21() { [[ -x "$1/bin/java" ]] && "$1/bin/java" -version 2>&1 | head -1 | grep -qE '"21(\.|")'; }
candidates=("${JAVA_HOME:-}")
command -v /usr/libexec/java_home >/dev/null 2>&1 && candidates+=("$(/usr/libexec/java_home -v 21 2>/dev/null)")
command -v brew >/dev/null 2>&1 && candidates+=("$(brew --prefix openjdk@21 2>/dev/null)/libexec/openjdk.jdk/Contents/Home")
command -v java >/dev/null 2>&1 && candidates+=("$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")")
for c in "${candidates[@]}"; do
  [[ -n "$c" ]] && is21 "$c" && { echo "$c"; exit 0; }
done
echo "ERROR: JDK 21 not found. Install Temurin/OpenJDK 21 and set JAVA_HOME." >&2
exit 1
