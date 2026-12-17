#!/bin/sh
# Gradle start up script for POSIX (requires Android Studio / Gradle wrapper JAR or system gradle)
APP_HOME=$(cd "$(dirname "$0")" && pwd)
if [ -f "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" ]; then
  exec java -Xmx2048m -jar "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" "$@"
elif command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
else
  echo "Gradle wrapper JAR not present. Open this project in Android Studio or run 'gradle wrapper --gradle-version 8.9' first." >&2
  exit 1
fi
