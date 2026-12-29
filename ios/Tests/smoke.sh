#!/bin/bash
# Supply an explicit, disposable simulator UUID and the --serve fixture path.
set -euo pipefail
umask 077
if [[ "$#" == 0 ]]; then
  echo 'Skipped. Use ios/Tests/smoke.sh <simulator UDID> <pair.local.json>'
  exit 0
fi
testCase=testPairHistoryScrollAndSend
if [[ "$#" == 3 && "$3" == --et ]]; then
  testCase=testLocalOverlay
elif [[ "$#" != 2 ]]; then
  echo 'Expected simulator UDID, fixture and optional --et.' >&2
  exit 2
fi
if [[  ! "$1" =~ ^[[:xdigit:]]{8}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{12}$ ]]; then
  echo 'Expected simulator UDID and a fresh loopback fixture.' >&2
  exit 2
fi
ios=$(cd "$(dirname "$0")/.." && pwd -P)
run=$(node --input-type=module - "$ios" "$2" <<'JS'
import {lstatSync,realpathSync,readFileSync} from 'node:fs'
import {dirname,basename,resolve} from 'node:path'
try {
  const root=resolve(process.argv[2],'../.local'), file=resolve(process.argv[3])
  const run=basename(dirname(file)).match(/^codex-lan-mobile-test-([a-zA-Z0-9]{6})$/)?.[1]
  if (!run || basename(file)!=='pair.local.json' || dirname(dirname(file))!==root ||
      realpathSync(file)!==file) throw Error()
  const stat=lstatSync(file)
  if (!stat.isFile() || stat.uid!==process.getuid() || stat.size>1024 || (stat.mode & 0o077)) throw Error()
  const qr=JSON.parse(readFileSync(file,'utf8'))
  if (!/^https:\/\/127\.0\.0\.1:[0-9]{4,5}$/.test(qr.address) || !/^[0-9a-f]{32}$/.test(qr.code) ||
      !/^[0-9a-f]{64}$/.test(qr.fingerprint) || qr.networkMode!=='lan' || !(Date.parse(qr.expiresAt)>Date.now())) throw Error()
  process.stdout.write(run)
} catch {
  console.error('Use the path reported by a fresh node scripts/test-mobile-gateway.mjs --serve instance.')
  process.exit(2)
}
JS
)
cd "$ios"
output="$ios/.local/smoke-$run"
if [[ -d "$output" ]]; then
  echo 'Each run needs its own fresh --serve fixture.' >&2
  exit 2
fi
if [[ -z "${DEVELOPER_DIR:-}" && -d /Applications/Xcode.app/Contents/Developer ]]; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
mkdir -p "$output"
echo "Simulator fixture app dev.codexlan.remote.ios.smoke.$run"
echo "Local result $output/Smoke.xcresult"
# Never send the JSON, PIN or code as command-line arguments, environment or logs.
xcodebuild test -project CodexLAN.xcodeproj -scheme CodexLANSmoke -configuration Smoke \
  -only-testing:"CodexLANUITests/LoopbackSmoke/$testCase" -destination "platform=iOS Simulator,id=$1" -parallel-testing-enabled NO \
  -derivedDataPath "$output/DerivedData" -resultBundlePath "$output/Smoke.xcresult" \
  CODEX_LAN_FIXTURE_RUN="$run" 2>&1 | \
  sed -E 's/[[:xdigit:]]{32,}/[hidden]/g; s/^.*Type .* into .*$/Entering simulator input/' | tee "$output/build.log"
test -f "$output/build.log"
if ! grep -qE "Test Case .*${testCase}.*passed" "$output/build.log"; then
  echo 'Simulator test did not pass or was skipped.' >&2
  exit 1
fi
