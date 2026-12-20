#!/bin/sh
# Installs the latest chipc release into ~/.local/bin (override with CHIPC_DIR).
set -eu
repo=onecu-21/semiconductor-mod
case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) target=x86_64-unknown-linux-gnu ;;
    Linux-aarch64) target=aarch64-unknown-linux-gnu ;;
    Darwin-arm64) target=aarch64-apple-darwin ;;
    *) echo "chipc: no release for $(uname -s) $(uname -m); build it from tool/ with cargo" >&2; exit 1 ;;
esac
dir=${CHIPC_DIR:-$HOME/.local/bin}
url=https://github.com/$repo/releases/latest/download/chipc-$target.tar.gz
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL "$url" -o "$tmp/chipc.tar.gz"
curl -fsSL "$url.sha256" -o "$tmp/sum"
actual=$( (sha256sum "$tmp/chipc.tar.gz" 2>/dev/null || shasum -a 256 "$tmp/chipc.tar.gz") | cut -d' ' -f1)
[ "$actual" = "$(cut -d' ' -f1 "$tmp/sum")" ] || { echo "chipc: checksum mismatch" >&2; exit 1; }
tar -xzf "$tmp/chipc.tar.gz" -C "$tmp"
mkdir -p "$dir"
install -m 755 "$tmp/chipc" "$dir/chipc"
echo "installed $dir/chipc"
case ":$PATH:" in *":$dir:"*) ;; *) echo "note: $dir is not on your PATH" ;; esac
