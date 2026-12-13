#!/bin/bash
# Build debug APK for the 2D radar app. Usage: ./build.sh [gradle args...]
# Default task: assembleDebug. Requires JDK 17 and Android SDK (platform 34).
set -e
cd "$(dirname "$0")"
if [ $# -eq 0 ]; then
  ./gradlew assembleDebug
else
  ./gradlew "$@"
fi
