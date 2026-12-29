#!/bin/sh
set -eu
umask 077
root=$(CDPATH= cd -P "$(dirname "$0")/.." && pwd -P)

# Finder launches .command files with a smaller PATH than an interactive shell.
is_node24() {
  case "$1" in /*) ;; *) return 1 ;; esac
  [ -f "$1" ] && [ -x "$1" ] && [ "$("$1" -p 'process.versions.node.split(".")[0]' </dev/null 2>/dev/null)" = 24 ]
}

if [ -n "${CODEX_MCP_NODE_PATH:-}" ]; then
  runtime=$CODEX_MCP_NODE_PATH
  if ! is_node24 "$runtime"; then
    echo "CODEX_MCP_NODE_PATH 必须指向可执行的 Node.js 24 绝对路径。" >&2
    exit 1
  fi
else
  runtime=
  for candidate in /Applications/ChatGPT.app/Contents/Resources/node \
    "$HOME/Applications/ChatGPT.app/Contents/Resources/node" \
    /Applications/Codex.app/Contents/Resources/node \
    "$HOME/Applications/Codex.app/Contents/Resources/node" \
    "$(command -v node || :)" \
    /opt/homebrew/opt/node@24/bin/node /usr/local/opt/node@24/bin/node \
    /opt/homebrew/bin/node /usr/local/bin/node \
    /Applications/ChatGPT.app/Contents/Resources/cua_node/bin/node; do
    if is_node24 "$candidate"; then runtime=$candidate; break; fi
  done
  if [ -z "$runtime" ]; then
    echo "未找到 Node.js 24。请安装后重试，或用 CODEX_MCP_NODE_PATH 指定路径。" >&2
    exit 1
  fi
fi

cd "$root"
case "${1:-mcp}" in
  open)
    # Keep the desktop client and manager in the foreground launcher itself.
    case "${2:-}" in
      '') exec "$runtime" "$root/desktop/daemon.mjs" --foreground ;;
      --no-browser) exec "$runtime" "$root/desktop/daemon.mjs" --foreground --no-browser ;;
      *) echo "open 仅支持 --no-browser 参数。" >&2; exit 2 ;;
    esac ;;
  resume) exec "$runtime" "$root/desktop/daemon.mjs" --foreground --no-browser --resume ;;
  mcp) exec "$runtime" "$root/desktop/mcp.mjs" ;;
  stop) exec "$runtime" "$root/scripts/stop-desktop-macos.mjs" ;;
  *) echo "参数应为 open、resume、mcp 或 stop。" >&2; exit 2 ;;
esac
