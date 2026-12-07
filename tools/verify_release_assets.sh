#!/usr/bin/env bash
# verify_release_assets.sh DIR vX.Y.Z | --permissions APK
set -euo pipefail
fail() { echo "verify: $*" >&2; exit 1; }
[[ $# == 2 || ( $# == 4 && $1 != --permissions && ( $3 == --from-commit || ( $3 == --test-fingerprint && ${CARTKIT_ALLOW_DRYRUN:-0} == 1 ) ) ) ]] || fail 'expected asset directory and tag, or --permissions APK'
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
sdk="${ANDROID_HOME:?}/build-tools/36.0.0"

permissions() {
    local perms
    perms=$("$sdk/aapt2" dump permissions "$1") || fail 'cannot read permissions'
    [[ $perms == *"package:"* ]] || fail 'missing package in permissions dump'
    if grep -Eq 'android\.permission\.(REQUEST_INSTALL_PACKAGES|ACCESS_BACKGROUND_LOCATION|SCHEDULE_EXACT_ALARM|USE_EXACT_ALARM)\b' <<<"$perms"; then
        fail 'forbidden Android permission'
    fi
}
if [[ $1 == --permissions ]]; then permissions "$2"; exit 0; fi
version_source=()
if [[ ${3:-} == --from-commit ]]; then version_source=(--from-commit "$4"); fi
code=$("$root/tools/check_release_version.sh" "$2" "${version_source[@]}")
cert=$(python3 -I "$root/tools/release_latest_json.py" fingerprint)
test_mode=false
if [[ ${3:-} == --test-fingerprint ]]; then
    test_mode=true
    [[ $4 =~ ^[0-9a-f]{64}$ && $4 != "$cert" ]] || fail 'expected a distinct test fingerprint'
    cert=$4
fi
version=${2#v}
cd -- "$1"
apk="cartkit-$version.apk"
shopt -s nullglob dotglob
entries=(*)
[[ ${#entries[@]} == 3 ]] || fail 'release must contain exactly APK, latest.json and SHA256SUMS'
for asset in "$apk" latest.json SHA256SUMS; do
    [[ -s $asset && -f $asset && ! -L $asset ]] || fail "missing or invalid $asset"
done
size=$(stat -c %s -- latest.json)
(( size <= 16384 )) || fail 'latest.json exceeds 16 KiB'
# Restrict input paths before invoking sha256sum on an external file.
awk -v apk="$apk" 'NF != 2 || length($1) != 64 || $1 !~ /^[0-9a-f]+$/ {exit 1}
    $2 == apk {a++} $2 == "latest.json" {j++} END {if (NR != 2 || a != 1 || j != 1) exit 1}' SHA256SUMS || fail 'invalid SHA256SUMS inventory'
sha256sum --strict -c SHA256SUMS || fail 'checksum mismatch'
signers=$("$sdk/apksigner" verify --print-certs "$apk")
fingerprints=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: (.*)$/\1/p' <<<"$signers")
dns=$(sed -nE 's/^Signer #[0-9]+ certificate DN: (.*)$/\1/p' <<<"$signers")
[[ $fingerprints == "$cert" ]] || fail 'signer count or fingerprint mismatch'
# Produkční certifikát má pevné DN. Testovací klíč váže přesný otisk výše, jeho DN je libovolné.
[[ $test_mode == true || $dns == 'CN=CartKit, C=CZ' ]] || fail 'unexpected signer DN'
permissions "$apk"
badging=$("$sdk/aapt2" dump badging "$apk")
package=$(sed -n '/^package: /p' <<<"$badging")
[[ $package == "package: name='cz.cartkit.app' "* ]] || fail 'unexpected package'
[[ " $package " == *" versionCode='$code' "* ]] || fail 'unexpected APK versionCode'
[[ " $package " == *" versionName='$version' "* ]] || fail 'unexpected APK versionName'
minimum=$(sed -nE "s/^(minSdkVersion|sdkVersion):'([0-9]+)'$/\2/p" <<<"$badging")
[[ $minimum =~ ^[0-9]+$ ]] || fail 'missing APK minSdk'
python3 -I "$root/tools/release_latest_json.py" check latest.json --apk "$apk" --cert "$cert" --version "$version" --min-sdk "$minimum"
