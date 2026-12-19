#!/bin/sh
# Compile Names.java, put it on the classpath and run a Jingle command on this project.
# Usage: start.sh [COMMAND [ARGUMENT...]], for example start.sh eval /api/names/Ada
set -eu
project=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
root=$(CDPATH= cd -P "$project/../../.." && pwd)
classes=$root/cli/target/java-example
mkdir -p "$classes"
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" --release 21 -d "$classes" "$project/Names.java"
export JINGLE_JAVA_CLASSPATH="$classes"
command=${1:-run}
[ $# -eq 0 ] || shift
exec "$root/jingle" "$command" "$project" "$@"
