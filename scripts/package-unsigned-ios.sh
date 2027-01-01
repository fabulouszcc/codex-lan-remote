#!/bin/bash
# Package an iPhone build from a tagged source tree, without a developer account.
set -euo pipefail
cd "$(dirname "$0")/.."
version="${1:?Usage: scripts/package-unsigned-ios.sh 1.0.0}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
tag="v$version"
export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
out="$PWD/.local/releases/$tag"
core="ios/.local/iphoneos/libeasytier_ios.a"
if [[ ! -s "$core" || ! -s ios/.local/iphoneos.xcconfig ]]; then
    echo "Build the device core using ET_RELEASE=1 bash scripts/build-mobile-et.sh iphoneos first" >&2
    exit 1
fi
mkdir -p "$out"
work="$(mktemp -d /private/tmp/CodexLAN-IPA.XXXXXXXX)"
trap 'rm -rf -- "$work"' EXIT
git archive "$tag" ios | tar -xf - -C "$work"
mkdir -p "$work/ios/.local/iphoneos" "$work/Payload"
cp "$core" "$work/$core"
cp ios/.local/iphoneos.xcconfig "$work/ios/.local/"
xcodebuild -quiet -jobs 2 -project "$work/ios/CodexLAN.xcodeproj" -scheme CodexLAN \
    -configuration Release -destination 'generic/platform=iOS' -derivedDataPath "$work/Derived" \
    CODE_SIGNING_ALLOWED=NO ONLY_ACTIVE_ARCH=NO ARCHS=arm64 build
app="$work/Payload/CodexLAN.app"
mv "$work/Derived/Build/Products/Release-iphoneos/CodexLAN.app" "$app"
git show "$tag:android/app/src/main/assets/easytier-NOTICES.txt" > "$app/easytier-notices.txt"
cat > "$app/easytier-source.txt" <<NOTICE
Codex LAN Remote $version for iOS includes EasyTier v2.7.0 (GNU LGPL v3).
License texts: easytier-notices.txt
Upstream source: https://github.com/EasyTier/EasyTier/tree/v2.7.0
Client source: https://github.com/fabulouszcc/codex-lan-remote/tree/$tag/ios
Native library build: https://github.com/fabulouszcc/codex-lan-remote/blob/$tag/scripts/build-mobile-et.sh
To relink a modified library, run scripts/build-mobile-et.sh iphoneos and rebuild the client in Xcode.
NOTICE
xcrun nm -gj "$app/CodexLAN" > "$work/symbols"
grep -qx '_easytier_ios_run_instance' "$work/symbols"
for bundle in "$app" "$app/PlugIns/CodexActivity.appex"; do
    plist="$bundle/Info.plist"
    exe="$bundle/$(plutil -extract CFBundleExecutable raw "$plist")"
    [[ -x "$exe" && ! -e "$bundle/_CodeSignature" && ! -e "$bundle/embedded.mobileprovision" ]]
    [[ "$(plutil -extract CFBundleShortVersionString raw "$plist")" == "$version" ]]
    [[ "$(plutil -extract DTPlatformName raw "$plist")" == iphoneos ]]
    [[ "$(xcrun lipo -archs "$exe")" == arm64 ]]
    # Xcode's build action leaves a local object-file map for dsymutil.
    xcrun strip -S -x "$exe"
    if codesign -d "$exe" 2>/dev/null; then echo "Unexpected signature in $exe" >&2; exit 1; fi
done
if LC_ALL=C grep -aErq '/Users/|/tmp/|/private/var/|/var/folders/|/\.local/|/Volumes/|/build/Documents/' "$app"; then
    echo "Unexpected build paths in app, check the native library" >&2
    exit 1
fi
ipa="codex-lan-$version-ios-arm64-unsigned.ipa"
(cd "$work" && /usr/bin/zip -Xqr "$ipa" Payload)
unzip -tq "$work/$ipa"
mv "$work/$ipa" "$out/$ipa"
shasum -a 256 "$out/$ipa"
