#!/bin/sh
# Packaged as 安装到 Codex.command at the root of the extracted macOS ZIP.
set -eu
umask 077

fail() {
  printf '%s\n' "$1" >&2
  exit 1
}

root=$(CDPATH= cd -P "$(/usr/bin/dirname "$0")" && pwd -P)
manifest="$root/.agents/plugins/marketplace.json"
plugin="$root/plugins/codex-lan-desktop"
[ -f "$manifest" ] && [ -f "$plugin/.codex-plugin/plugin.json" ] &&
  [ -f "$plugin/.mcp.json" ] && [ -f "$plugin/scripts/launch-macos.sh" ] &&
  [ -f "$plugin/desktop/mcp.mjs" ] && [ -f "$plugin/skills/phone-settings/SKILL.md" ] ||
  fail '请先完整解压 Mac 发布包，在解压目录内双击「安装到 Codex.command」。'

field() {
  /usr/bin/plutil -extract "$2" raw -expect string "$1"
}
[ "$(field "$manifest" name)" = codex-lan-local ] &&
  [ "$(field "$manifest" plugins.0.name)" = codex-lan-desktop ] &&
  [ "$(field "$manifest" plugins.0.source.source)" = local ] &&
  [ "$(field "$manifest" plugins.0.source.path)" = ./plugins/codex-lan-desktop ] &&
  [ "$(field "$plugin/.codex-plugin/plugin.json" name)" = codex-lan-desktop ] ||
  fail '手机连接插件目录信息不匹配，请重新解压 Mac 发布包。'

# Use the same desktop binaries as server/desktop-binary.mjs, never a PATH alias.
cli=
for apps in /Applications "$HOME/Applications"; do
  for app in ChatGPT.app Codex.app; do
    resources="$apps/$app/Contents/Resources"
    for candidate in "$resources/codex-cli/CodexCLI.app/Contents/MacOS/codex" "$resources/codex"; do
      if [ -f "$candidate" ] && [ -x "$candidate" ]; then
        cli=$candidate
        break 3
      fi
    done
  done
done
[ -n "$cli" ] || fail '未找到桌面内置 Codex，请先将新版 ChatGPT 或 Codex 放入「应用程序」文件夹。'

# Avoid treating the extracted package itself as a project-local marketplace.
cd /
sources=$("$cli" plugin marketplace list --json) ||
  fail '无法读取 Codex 插件市场，请确认桌面应用已更新并支持本地插件。'
count=$(printf '%s' "$sources" | /usr/bin/plutil -extract marketplaces raw -expect array -) ||
  fail '无法识别 Codex 插件市场列表，已停止安装。'
registered=no
i=0
while [ "$i" -lt "$count" ]; do
  name=$(printf '%s' "$sources" | field - "marketplaces.$i.name") ||
    fail '无法读取插件市场名称，已停止安装。'
  if [ "$name" = codex-lan-local ]; then
    prior=$(printf '%s' "$sources" | field - "marketplaces.$i.root") ||
      fail '无法核对已有手机连接插件目录，已停止安装。'
    [ "$prior" -ef "$root" ] ||
      fail "手机连接已注册到「$prior」。请将完整发布包放回该位置后再运行安装器，原有注册已保留。"
    registered=yes
  fi
  i=$((i + 1))
done
if [ "$registered" = no ]; then
  "$cli" plugin marketplace add "$root" --json >/dev/null ||
    fail '注册手机连接插件目录失败。若移动过安装目录，请放回原位置再试。'
fi
"$cli" plugin add codex-lan-desktop@codex-lan-local --json >/dev/null ||
  fail '安装手机连接插件失败，请保留解压目录，检查上方提示后重试。'

printf '%s\n' '已安装「手机连接」。请保留当前解压目录，勿移动或删除。' \
  '在 Codex 中使用「手机连接」插件，输入「打开手机连接设置」，按需开启「随 Codex 启动」。' \
  '若当前聊天尚未显示插件，请刷新插件或打开新聊天。'
