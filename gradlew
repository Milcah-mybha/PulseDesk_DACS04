#!/bin/sh
APP_BASE_NAME=`basename "$0"`
APP_HOME=$(cd "$(dirname "$0")" && pwd)
CLASSPATH="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

is_java17() {
    [ -n "$1" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -q 'version "17\.'
}

if ! is_java17 "${JAVA_HOME:-}"; then
    for candidate in \
        "$HOME/.jdks/temurin-17" \
        "$HOME/.jdks/jbr-17.0.14" \
        "/home/my/.jdks/jbr-17.0.14" \
        /usr/lib/jvm/java-17-* \
        "$HOME"/.jdks/*17*
    do
        if is_java17 "$candidate"; then
            JAVA_HOME="$candidate"
            export JAVA_HOME
            break
        fi
    done
fi

if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ] ; then
    JAVACMD="$JAVA_HOME/bin/java"
else
    JAVACMD="java"
fi

exec "$JAVACMD" "-Dorg.gradle.appname=$APP_BASE_NAME" -classpath "$CLASSPATH" org.gradle.wrapper.GradleWrapperMain "$@"
