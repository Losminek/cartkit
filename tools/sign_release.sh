#!/usr/bin/env bash
# sign_release.sh X.Y.Z --approved-sha256 HASH --keystore PATH --alias NAME [--notes-cs TEXT] [--notes-en TEXT]
#                 [--test-fingerprint HASH] [--resume-from WORK_DIRECTORY]
#                 [--released YYYY-MM-DD] [--upload --drop-mapping]
# sign_release.sh --print-fingerprint --keystore PATH --alias NAME
set -euo pipefail
umask 077
fail() { echo "sign: $*" >&2; exit 1; }
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
repo=Losminek/cartkit
version='' key='' alias_name='' fingerprint=false upload=false drop=false
approved='' test_cert='' resume=''
notes=()
released=$(date -u +%F)
while (($#)); do
    case "$1" in
        --approved-sha256) approved=${2:?}; shift 2 ;;
        --test-fingerprint) test_cert=${2:?}; shift 2 ;;
        --resume-from) resume=${2:?}; shift 2 ;;
        --keystore) key=${2:?}; shift 2 ;;
        --alias) alias_name=${2:?}; shift 2 ;;
        --notes-cs|--notes-en) notes+=("$1" "${2:?}"); shift 2 ;;
        --released) released=${2:?}; shift 2 ;;
        --print-fingerprint) fingerprint=true; shift ;;
        --upload) upload=true; shift ;;
        --drop-mapping) drop=true; shift ;;
        -*) fail 'unknown option' ;;
        *) [[ -z $version ]] || fail 'too many arguments'; version=$1; shift ;;
    esac
done
[[ -f $key && -n $alias_name ]] || fail 'expected --keystore PATH and --alias NAME'
key=$(realpath -e -- "$key")
parent=$(dirname -- "$key")
while true; do
    if [[ -f $parent/.git || -f $parent/.git/HEAD || -L $parent/.git || ( -f $parent/HEAD && -d $parent/objects ) ]]; then
        fail 'keystore inside a Git repository'
    fi
    [[ $parent != / ]] || break
    parent=$(dirname -- "$parent")
done
[[ -t 0 ]] || fail 'interactive terminal required'

read_password() {
    # Install the cleanup before changing terminal flags, and hide input before the prompt.
    set +x
    set +a
    unset signing_password
    local terminal
    terminal=$(tty)
    original_stty=$(stty -g)
    trap 'unset signing_password; stty "$original_stty"' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    stty -echo
    printf 'Keystore password: ' > "$terminal"
    IFS= read -rs signing_password || fail 'could not read keystore password'
    stty "$original_stty"
    printf '\n' > "$terminal"
}

alias_fingerprint() {
    # Only public DER bytes enter the pipe. An empty stream must not yield a usable pin.
    CARTKIT_STORE_PASS=$signing_password keytool -exportcert -keystore "$key" -alias "$alias_name" \
        -storepass:env CARTKIT_STORE_PASS </dev/null |
        python3 -I -c 'import hashlib, sys
der = sys.stdin.buffer.read()
if not der: sys.exit("keytool returned an empty certificate")
print(hashlib.sha256(der).hexdigest())'
}

if "$fingerprint"; then
    tag=$("$root/tools/check_release_version.sh" --print-tag)
else
    tag="v$version"
    "$root/tools/check_release_version.sh" "$tag" >/dev/null
fi
git -C "$root" rev-parse --git-dir >/dev/null || fail 'expected a release checkout'
tagged=
if git -C "$root" show-ref --verify --quiet "refs/tags/$tag"; then
    head=$(git -C "$root" rev-parse HEAD)
    tagged=$(git -C "$root" rev-parse "refs/tags/$tag^{commit}")
    [[ $head == "$tagged" ]] || fail 'HEAD differs from release tag'
fi
if "$fingerprint"; then
    read_password
    alias_fingerprint
    unset signing_password
    exit
fi
if [[ -z $tagged && ${CARTKIT_ALLOW_DRYRUN:-0} != 1 ]]; then fail 'production signing requires the local release tag'; fi
pin_commit=${tagged:-$(git -C "$root" rev-parse --verify HEAD)}
pin_blob="$pin_commit:docs/distribuce.md"
git -C "$root" show "$pin_blob" | cmp -s -- - "$root/docs/distribuce.md" || fail 'working distribution document differs from release commit'
production=$(git -C "$root" show "$pin_blob" | python3 -I "$root/tools/release_latest_json.py" fingerprint --stdin)
[[ $approved =~ ^[0-9a-f]{64}$ ]] || fail 'expected --approved-sha256 from the reviewed unsigned APK'
expected=$production
verify_args=()
if "$upload" && ! "$drop"; then fail 'archive the mapping first and use --upload --drop-mapping'; fi
sdk="${ANDROID_HOME:?}/build-tools/36.0.0"
work=$(mktemp -d "${TMPDIR:-/tmp}/cartkit-release.XXXXXXXX")
mkdir "$work/signed"
echo "Working directory: $work"
apk=cartkit-$version.apk
unsigned=cartkit-$version-unsigned.apk
mapping=cartkit-$version-mapping.txt

check_draft() {
    local state title
    state=$(gh release view "$tag" -R "$repo" --json isDraft --jq .isDraft)
    [[ $state == true ]] || fail 'release is not a draft'
    title=$(gh release view "$tag" -R "$repo" --json name --jq .name)
    if [[ $title == *'zkušební běh'* ]]; then
        [[ ${CARTKIT_ALLOW_DRYRUN:-0} == 1 ]] || fail 'dry-run draft needs explicit opt-in'
        [[ $test_cert =~ ^[0-9a-f]{64}$ && $test_cert != "$production" ]] || fail 'distinct --test-fingerprint required'
        expected=$test_cert
        verify_args=(--test-fingerprint "$test_cert")
    elif [[ ${CARTKIT_ALLOW_DRYRUN:-0} == 1 || -n $test_cert ]]; then
        fail 'dry-run flag on a production draft'
    fi
}
check_draft
gh release download "$tag" -R "$repo" --dir "$work/draft"
draft="$work/draft"
signed="$work/signed"
# Once the new checksum file is uploaded, a retry verifies the remote signed set before cleanup.
already_signed=false
[[ -s "$draft/SHA256SUMS" ]] || fail 'missing draft SHA256SUMS; restore the verified checksums from the previous work directory'
if [[ -f "$draft/$apk" && -f "$draft/latest.json" ]] && awk -v n="$apk" '$2==n {ok=1} END{exit !ok}' "$draft/SHA256SUMS"; then
    [[ -n $resume && -f $resume/approved.sha256 && $(cat -- "$resume/approved.sha256") == "$approved" ]] ||
        fail 'already signed: supply the matching local signing directory with --resume-from'
    for asset in "$apk" latest.json SHA256SUMS; do
        cmp -s -- "$resume/signed/$asset" "$draft/$asset" || fail 'remote asset differs from the local signing result'
    done
    already_signed=true
    cp -- "$draft/$apk" "$draft/latest.json" "$draft/SHA256SUMS" "$signed/"
else
    expected_sum=$(awk -v n="$unsigned" '$2==n {print $1}' "$draft/SHA256SUMS")
    [[ $expected_sum =~ ^[0-9a-f]{64}$ ]] || fail 'expected exactly one draft checksum for the unsigned APK'
    (cd -- "$draft" && printf '%s  %s\n' "$expected_sum" "$unsigned" | sha256sum --strict -c -) || fail 'draft checksum mismatch'
    [[ $expected_sum == "$approved" ]] || fail 'approved APK checksum mismatch'
    read_password
    alias_cert=$(alias_fingerprint)
    [[ $alias_cert == "$expected" ]] || fail 'keystore alias fingerprint mismatch'
    "$sdk/zipalign" -P 16 -f 4 "$draft/$unsigned" "$work/aligned.apk"
    "$sdk/zipalign" -c -P 16 4 "$work/aligned.apk"
    CARTKIT_STORE_PASS=$signing_password "$sdk/apksigner" sign --v4-signing-enabled false \
        --ks "$key" --ks-key-alias "$alias_name" --ks-pass env:CARTKIT_STORE_PASS --key-pass env:CARTKIT_STORE_PASS \
        --out "$signed/$apk" "$work/aligned.apk" </dev/null
    unset signing_password
    signer=$("$sdk/apksigner" verify --print-certs "$signed/$apk")
    cert=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: (.*)$/\1/p' <<<"$signer")
    [[ $cert == "$expected" ]] || fail 'signed certificate differs from expected fingerprint'
    minimum=$("$sdk/aapt2" dump badging "$signed/$apk" | sed -nE "s/^(minSdkVersion|sdkVersion):'([0-9]+)'$/\2/p")
    python3 -I "$root/tools/release_latest_json.py" build --version "$version" --min-sdk "$minimum" --cert "$cert" \
        --released "$released" --apk "$signed/$apk" --out "$signed/latest.json" "${notes[@]}"
    (cd -- "$signed" && sha256sum -- "$apk" latest.json > SHA256SUMS)
fi
"$sdk/zipalign" -c -P 16 4 "$signed/$apk"
"$root/tools/verify_release_assets.sh" "$signed" "$tag" "${verify_args[@]}"
printf '%s\n' "$approved" > "$work/approved.sha256"
if "$upload"; then
    check_draft
    if ! "$already_signed"; then
        gh release upload "$tag" -R "$repo" --clobber "$signed/$apk" "$signed/latest.json"
        gh release upload "$tag" -R "$repo" --clobber "$signed/SHA256SUMS"
    fi
    for asset in "$unsigned" "$mapping"; do
        if [[ -f "$draft/$asset" ]]; then gh release delete-asset "$tag" "$asset" -R "$repo" --yes; fi
    done
    jq -r '.notes.cs, "", .notes.en' "$signed/latest.json" > "$work/notes.md"
    gh release edit "$tag" -R "$repo" --notes-file "$work/notes.md"
    echo 'Draft updated. Run the manual publish workflow to verify the remote assets.'
fi
