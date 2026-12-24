#!/usr/bin/env bash
# Builds Shadow VPN's lantern.exe source: radiance's cmd/lantern (the version the pinned
# getlantern/lantern go.mod requires) plus the "identity" subcommand (shadowvpn_identity.go).
# Usage: patch-lantern-cli.sh <getlantern/lantern checkout>   (run with go on PATH)
set -euo pipefail
SRC="$1"
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$SRC"
RAD_DIR="$(go list -mod=mod -m -f '{{.Dir}}' github.com/getlantern/radiance)"
# Git Bash on the Windows runner: turn C:\...\pkg\mod\... into a path globs work on.
if command -v cygpath >/dev/null 2>&1; then RAD_DIR="$(cygpath -u "$RAD_DIR")"; fi
[ -f "$RAD_DIR/cmd/lantern/lantern.go" ] || { echo "radiance cmd/lantern not found in $RAD_DIR"; exit 1; }
DST="$SRC/cmd/shadowvpn-lantern"
rm -rf "$DST"
mkdir -p "$DST"
for f in "$RAD_DIR"/cmd/lantern/*.go; do
  case "$f" in *_test.go) continue ;; esac
  cp "$f" "$DST/"
done
chmod -R u+w "$DST"
cp "$HERE/shadowvpn_identity.go" "$DST/"
# Register the subcommand in the args struct and in run().
perl -0pi -e 's/(\n(\s*)Version(\s+)\*VersionCmd([^\n]*))/\n$2Identity$3*IdentityCmd `arg:"subcommand:identity" help:"show or set the time zone and locale the daemon reports (Shadow VPN)"`$1/' "$DST/lantern.go"
perl -0pi -e 's/(\n(\s*)case a\.Version != nil:)/\n$2case a.Identity != nil:\n$2\treturn runIdentity(ctx, c, a.Identity)$1/' "$DST/lantern.go"
grep -q 'Identity *\*IdentityCmd' "$DST/lantern.go" || { echo "patch failed: args struct"; exit 1; }
grep -q 'runIdentity(ctx, c, a.Identity)' "$DST/lantern.go" || { echo "patch failed: run switch"; exit 1; }
echo "patched CLI in $DST"
