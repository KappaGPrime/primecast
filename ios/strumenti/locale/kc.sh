#!/bin/bash
# kc.sh <uscita> sorgenti...   compila con il Kotlin dentro Gradle
O=$1; shift; G=/opt/gradle/lib; CP=$(ls $G/kotlin-compiler-embeddable-*.jar $G/kotlin-stdlib-2*.jar $G/kotlin-script-runtime*.jar $G/kotlin-reflect*.jar $G/kotlinx-coroutines-core-jvm*.jar $G/trove4j*.jar $G/annotations-24*.jar $G/kotlin-daemon-embeddable*.jar | tr '\n' ':')
JAVA_TOOL_OPTIONS= java -Xmx3g -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$(ls $G/kotlin-stdlib-2*.jar):$KCP" -d $O -nowarn -jvm-target 17 "$@"
