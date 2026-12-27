#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Modified by lavin33, 2026-12-04
# Sign the six outputs of `just artifacts` without running Gradle or contacting any server.
set -euo pipefail
umask 077
export LC_ALL=C
fail() { echo "$*" >&2; exit 1; }
[[ $# == 4 ]] || fail "Usage: $0 UNSIGNED_DIR KEYSTORE PASSWORD_FILE NEW_OUTPUT_DIR"
input=$1
store=$2
password=$3
out=$4
[[ ! -e $out && ! -L $out ]] || fail "Refusing to replace $out"
version=0.3.19.252432-rvx.2
code=252432384
signer=1220ca01285ebd7833c5a39ee0f661392f679e7f4f52bbbe54fc588c72413283

# Check the public certificate before permitting any signatures.
cert=$(keytool -exportcert -alias rvx-gmscore -keystore "$store" -storetype PKCS12 \
    -storepass:file "$password" | sha256sum)
[[ ${cert%% *} == "$signer" ]] || fail 'Not the RVX GmsCore release key'

check_input() {
    local apk=$1 edition=$2 profile=$3 expected=$version abis badging label='RVX GmsCore'
    [[ -f $apk && ! -L $apk ]] || fail "Missing or unsafe input: $apk"
    if [[ $edition == lite ]]; then expected+=-lite; label+=' Lite'; fi
    badging=$(aapt2 dump badging "$apk")
    [[ $badging == *"package: name='app.rvx.android.gms' versionCode='$code' versionName='$expected'"* ]] ||
        fail "Wrong package or version: $apk"
    [[ $badging == *"application-label:'$label'"* && $badging != *application-debuggable* ]] ||
        fail "Wrong label or debuggable build: $apk"
    case $profile in
        arm) abis='arm64-v8a armeabi-v7a' ;;
        intel) abis='x86 x86_64' ;;
        universal) abis='arm64-v8a armeabi-v7a x86 x86_64' ;;
    esac
    [[ $(unzip -Z1 "$apk" | awk -F/ '$1=="lib" && /\.so$/ {print $2}' | sort -u | paste -sd ' ') == "$abis" ]] ||
        fail "Wrong native profile: $apk"
    zipalign -c 4 "$apk"
}

for edition in full lite; do
    for profile in arm intel universal; do
        check_input "$input/$edition-$profile.apk" "$edition" "$profile"
    done
done

stage=$(mktemp -d -- "$out.tmp.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
for edition in full lite; do
    for profile in arm intel universal; do
        output="$stage/rvx-gmscore-$version-$edition-$profile.apk"
        flock --close "$HOME/.rvx-build.lock" apksigner sign --ks "$store" --ks-key-alias rvx-gmscore \
            --ks-pass "file:$password" --v4-signing-enabled false --out "$output" "$input/$edition-$profile.apk"
        verified=$(apksigner verify --verbose --print-certs "$output")
        actual=$(awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print $NF}' <<<"$verified")
        [[ $actual == "$signer" ]] || fail "Unexpected signer: $output"
        zipalign -c 4 "$output"
    done
done
(
    cd "$stage"
    sha256sum -- *.apk >SHA256SUMS
    sha256sum -c SHA256SUMS
)
mv -Tn -- "$stage" "$out"
[[ ! -e $stage ]] || fail "Destination already exists: $out"
trap - EXIT
