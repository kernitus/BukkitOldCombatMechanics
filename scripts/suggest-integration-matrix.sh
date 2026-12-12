#!/bin/sh
set -eu

usage() {
  cat <<'USAGE'
Usage: scripts/suggest-integration-matrix.sh [-h] [changed-path ...]

Suggests a small integration-test matrix from changed paths. With no paths, it
tries git diff --name-only. Suggestions are conservative hints, not a quality
gate.
USAGE
}

case "${1:-}" in
  -h|--help)
    usage
    exit 0
    ;;
esac

repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)

if [ "$#" -eq 0 ]; then
  if command -v git >/dev/null 2>&1 && git -C "$repo_root" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    set -- $(git -C "$repo_root" diff --name-only -- src src/integrationTest build.gradle.kts gradle.properties || true)
  fi
fi

versions="1.19.2,1.21.11"
reason="modern Paper coverage"
config_only=true
legacy=false

for path in "$@"; do
  case "$path" in
    src/main/resources/config.yml|*/Config.java|*/ConfigUtils.java|*/OCMConfigHandler.java|*/ModesetListener.java)
      legacy=true
      continue ;;
    *Module*|*reflection*|*nms*|*legacy*|*1_12*) legacy=true ;;
  esac
  config_only=false
done

filters=""
if [ "$legacy" = true ]; then
  versions="1.12,$versions"
  reason="include legacy Paper alongside modern versions"
  if [ "$config_only" = true ]; then
    filters="*(Module|Config|Modeset)*"
  fi
fi

printf 'Recommended versions: %s\n' "$versions"
printf 'Reason: %s\n' "$reason"
[ -z "$filters" ] || printf 'Suggested filter: %s\n' "$filters"
printf 'Run with: scripts/run-integration-matrix.sh -v %s' "$versions"
[ -z "$filters" ] || printf " -s '%s'" "$filters"
printf '\n'
