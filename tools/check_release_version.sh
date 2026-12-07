#!/usr/bin/env bash
# Read version declarations as data, optionally from the verified release commit.
set -euo pipefail
[[ $# == 1 || ( $# == 3 && $2 == --from-commit && $3 =~ ^([0-9a-f]{40}|[0-9a-f]{64})$ ) ]] || {
    echo 'usage: check_release_version.sh vX.Y.Z | --print-tag [--from-commit OID]' >&2; exit 2
}
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
commit=${3:-}
read_config() {
    if [[ -n $commit ]]; then git -C "$root" show "$commit:$1"; else cat -- "$root/$1"; fi
}
build=$(read_config androidApp/build.gradle.kts)
properties=$(read_config gradle.properties)
version=$(sed -nE 's/^val cartkitVersion = providers\.gradleProperty\("cartkitVersion"\)\.getOrElse\("([^"]+)"\)$/\1/p' <<<"$build")
mapfile -t overrides < <(sed -nE 's/^[[:space:]]*cartkitVersion([[:space:]]*[:=][[:space:]]*|[[:space:]]+)(.*)$/\2/p' <<<"$properties")
(( ${#overrides[@]} <= 1 )) || { echo 'Duplicate cartkitVersion property' >&2; exit 1; }
if (( ${#overrides[@]} )); then version=${overrides[0]}; fi
web=$(sed -nE 's/^[[:space:]]*cartkitWebBase([[:space:]]*[:=][[:space:]]*|[[:space:]]+)(.*)$/\2/p' <<<"$properties")
[[ $web == 'https://www.daniel.losak.cz/cartkit' ]] || { echo 'Unexpected cartkitWebBase' >&2; exit 1; }
[[ "$version" =~ ^(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$ ]] || { echo 'Invalid cartkitVersion declaration' >&2; exit 1; }
major=${BASH_REMATCH[1]} minor=${BASH_REMATCH[2]} patch=${BASH_REMATCH[3]}
code=$((major * 10000 + minor * 100 + patch))
(( major <= 20000 && code > 0 )) || { echo 'Version out of range' >&2; exit 1; }
if [[ "$1" == --print-tag ]]; then echo "v$version"; exit 0; fi
[[ "$1" == "v$version" ]] || { echo 'Tag differs from cartkitVersion' >&2; exit 1; }
echo "$code"
