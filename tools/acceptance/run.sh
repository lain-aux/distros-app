#!/usr/bin/env bash
# The card rule and the "nothing to bring back" sentences, exercised on a JVM.
#
# No phone, no emulator: it compiles the three pure files the rules live in plus
# the harness, and runs the acceptance cases. It says nothing about how the app
# looks; it only says the rule decides what it is supposed to decide.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
: "${JAVA_HOME:?set JAVA_HOME to a JDK 17}"
: "${GRADLE_USER_HOME:?set GRADLE_USER_HOME to the Gradle home with the Kotlin jars cached}"
# The compiler and its stdlib have to be the same version: a mismatched pair
# fails on kotlin.jvm.internal markers before it compiles anything.
# The compiler and its stdlib have to be the same version. A version whose
# kotlin-reflect is also cached is preferred (some compiler builds need it);
# otherwise the oldest pair is taken, which is the one that runs without it.
kc=""; std=""; ref=""
pick() {
  for cand in $(find "$GRADLE_USER_HOME" -name 'kotlin-compiler-embeddable-*.jar' | sort $1); do
    v=$(basename "$cand" | sed 's/kotlin-compiler-embeddable-//; s/\.jar$//')
    s1=$(find "$GRADLE_USER_HOME" -path "*/kotlin-stdlib/$v/*" -name "kotlin-stdlib-$v.jar" | head -1)
    [ -n "$s1" ] || continue
    r1=$(find "$GRADLE_USER_HOME" -path "*/kotlin-reflect/$v/*" -name "kotlin-reflect-$v.jar" | head -1)
    if [ "$2" = "need-reflect" ] && [ -z "$r1" ]; then continue; fi
    kc=$cand; std=$s1; ref=$r1; return 0
  done
  return 1
}
pick -r need-reflect || pick "" any
[ -n "$kc" ] || { echo "no complete Kotlin toolchain in $GRADLE_USER_HOME" >&2; exit 1; }
# From the module cache only: the transforms cache holds Gradle's rewritten
# copies of these jars, and those are not usable as a compiler classpath.
cor=$(find "$GRADLE_USER_HOME/caches/modules-2" -name 'kotlinx-coroutines-core-jvm-*.jar' | sort | head -1)
ann=$(find "$GRADLE_USER_HOME/caches/modules-2" -name 'annotations-13.0.jar' | sort | head -1)
out=$(mktemp -d)
"$JAVA_HOME/bin/java" -cp "$kc:$std:$ref:$cor:$ann" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -nowarn -cp "$std" -d "$out" \
  "$here/Harness.kt" \
  "$root/app/src/main/java/dev/auroxion/distros/data/ShowNotice.kt" \
  "$root/app/src/main/java/dev/auroxion/distros/data/SessionCard.kt" \
  "$root/app/src/main/java/dev/auroxion/distros/data/SessionLog.kt" \
  "$root/app/src/main/java/dev/auroxion/distros/data/PrimaryAction.kt" \
  "$root/app/src/main/java/dev/auroxion/distros/data/LookCodec.kt" 2>&1 | grep -v '^warning:' || true
"$JAVA_HOME/bin/java" -cp "$out:$std" HarnessKt
