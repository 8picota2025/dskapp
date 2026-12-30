#!/usr/bin/env bash
# Compila, pasa las pruebas y deja la APK firmada en la raíz del repo.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME_ANDROID:-$HOME/Android/jdk-21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
./gradlew --console=plain -q testDebugUnitTest lintRelease assembleRelease
cp app/build/outputs/apk/release/app-release.apk DSK.apk
"$ANDROID_HOME"/build-tools/37.0.0/apksigner verify --print-certs DSK.apk | head -2
ls -l DSK.apk
