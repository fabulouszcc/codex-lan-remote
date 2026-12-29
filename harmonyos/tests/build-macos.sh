#!/bin/bash
# Hvigor rejects non-ASCII project paths. Build a private source copy and
# return just the unsigned simulator HAP, without copying any signing data.
set -euo pipefail
umask 077
project="$(cd "$(dirname "$0")/.." && pwd -P)"
studio="${DEVECO_STUDIO_HOME:-$HOME/Applications/DevEco-Studio.app}"
if [[ ! -d "$studio" && -z "${DEVECO_STUDIO_HOME:-}" ]]; then
  studio=/Applications/DevEco-Studio.app
fi
tools="$studio/Contents/tools"
if [[ ! -x "$tools/hvigor/bin/hvigorw" ]]; then
  echo 'Set DEVECO_STUDIO_HOME to the installed DevEco-Studio.app.' >&2
  exit 1
fi
export DEVECO_SDK_HOME="$studio/Contents/sdk"
export JAVA_HOME="$studio/Contents/jbr/Contents/Home"
export PATH="$tools/node/bin:$tools/ohpm/bin:$tools/hvigor/bin:$JAVA_HOME/bin:$PATH"
work="$(mktemp -d /private/tmp/CodexLAN-Harmony.XXXXXXXX)"
trap 'rm -rf -- "$work"' EXIT
cd "$project"
mkdir "$work/entry"
cp -R AppScope hvigor build-profile.json5 hvigorfile.ts oh-package.json5 "$work/"
cp -R entry/src entry/build-profile.json5 entry/hvigorfile.ts entry/oh-package.json5 "$work/entry/"
if [[ -s .local/arm64-v8a/libeasytier_ios.a ]]; then
  mkdir -p "$work/.local/arm64-v8a"
  cp .local/arm64-v8a/libeasytier_ios.a "$work/.local/arm64-v8a/"
fi
cd "$work"
ohpm install
hvigorw assembleHap --mode module -p module=entry@default -p product=default -p buildMode=debug --no-daemon
artifact=entry/build/default/outputs/default/entry-default-unsigned.hap
test -s "$artifact"
mkdir -p "$project/.local"
cp "$artifact" "$project/.local/entry-default-unsigned.hap"
echo "$project/.local/entry-default-unsigned.hap"
