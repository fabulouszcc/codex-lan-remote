#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .local
plutil -lint ActivityInfo.plist Info.plist SmokeInfo.plist CodexLAN.xcodeproj/project.pbxproj
xmllint --noout CodexLAN.xcodeproj/xcshareddata/xcschemes/*.xcscheme
swiftc -frontend -parse -target arm64-apple-ios18.0-simulator UITests/*.swift
swiftc -frontend -parse -target arm64-apple-ios18.0 Sources/*.swift Shared/*.swift LiveActivity/*.swift
options=(-swift-version 5 -target "$(uname -m)-apple-macosx15.0" -module-cache-path .local/modules)
swiftc "${options[@]}" Sources/EasyTier.swift Sources/Models.swift Sources/Controls.swift Sources/Gateway.swift \
  Sources/MarkdownBlock.swift Sources/ReplyReveal.swift Tests/Integration.swift -o .local/check
node ../scripts/test-mobile-gateway.mjs .local/check
