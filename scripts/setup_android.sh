#!/usr/bin/env bash
# The GitHub-hosted ubuntu-24.04 image includes JDK 21 and the Android command-line tools.
set -euo pipefail
export JAVA_HOME="${JAVA_HOME_21_X64:?Missing JDK 21}"
export PATH="$JAVA_HOME/bin:$PATH"
echo "JAVA_HOME=$JAVA_HOME" >> "$GITHUB_ENV"
echo "$JAVA_HOME/bin" >> "$GITHUB_PATH"
packages=()
if [[ ! -x "$ANDROID_HOME/build-tools/37.0.0/apksigner" ]]; then
  packages+=("build-tools;37.0.0")
fi
if [[ "${1:-}" == build ]]; then
  if [[ ! -f "$ANDROID_HOME/platforms/android-35/android.jar" ]]; then packages+=("platforms;android-35"); fi
  if [[ ! -x "$ANDROID_HOME/build-tools/36.0.0/aapt" ]]; then packages+=("build-tools;36.0.0"); fi
fi
if (( ${#packages[@]} )); then sdkmanager --install "${packages[@]}"; fi
java -version
