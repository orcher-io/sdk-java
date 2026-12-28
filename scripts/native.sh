#!/usr/bin/env bash
# Gets the core library for every platform from sdk-core's release, whose
# version is coreVersion in gradle.properties, into build/native. It checks that
# sdk-core's own workflow built each file, which takes GitHub's gh, signed in or
# with GH_TOKEN. With the names of platforms, such as linux-x86_64, it gets only
# theirs.
set -euo pipefail
cd "$(dirname "$0")/.."

only=" $* "
version=$(sed -n 's/^coreVersion=//p' gradle.properties)
releases=${CORE_RELEASES_URL:-https://github.com/orcher-io/sdk-core/releases/download}
command -v gh >/dev/null || { echo "gh is missing: https://cli.github.com" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

fetch() { # <our name> <sdk-core's name> <file>
  [ "$only" = "  " ] || [[ "$only" == *" $1 "* ]] || return 0
  local archive=orcher_core-$2.tar.gz
  for file in "$archive" "$archive.sha256"; do
    curl -fsSL --retry 3 -o "$work/$file" "$releases/v$version/$file" ||
      { echo "sdk-core $version has no $file" >&2; return 1; }
  done
  local want got
  want=$(cut -d' ' -f1 "$work/$archive.sha256")
  got=$( (sha256sum "$work/$archive" 2>/dev/null || shasum -a 256 "$work/$archive") | cut -d' ' -f1)
  got=${got#\\} # which Windows puts before a path with backslashes
  [ "$want" = "$got" ] || { echo "$archive is not what its checksum says" >&2; return 1; }
  # Whoever can replace the archive can replace its checksum too, but can't sign
  # it as sdk-core's workflow does.
  gh attestation verify "$work/$archive" --repo orcher-io/sdk-core \
    --signer-workflow orcher-io/sdk-core/.github/workflows/c-libraries.yml \
    --source-ref refs/heads/main >/dev/null ||
    { echo "$archive was not built by sdk-core's workflow, or gh can't tell" >&2; return 1; }
  mkdir -p "build/native/$1"
  tar -xzf "$work/$archive" -C "$work"
  mv "$work/orcher_core-$2/$3" "build/native/$1/$3"
}

rm -rf build/native
fetch linux-x86_64 x86_64-unknown-linux-gnu liborcher_core.so
fetch linux-aarch64 aarch64-unknown-linux-gnu liborcher_core.so
fetch linux-x86_64-musl x86_64-unknown-linux-musl liborcher_core.so
fetch linux-aarch64-musl aarch64-unknown-linux-musl liborcher_core.so
fetch macos-x86_64 x86_64-apple-darwin liborcher_core.dylib
fetch macos-aarch64 aarch64-apple-darwin liborcher_core.dylib
fetch windows-x86_64 x86_64-pc-windows-msvc orcher_core.dll
fetch windows-aarch64 aarch64-pc-windows-msvc orcher_core.dll
[ -d build/native ] || { echo "no such platform:$only" >&2; exit 1; }
echo "sdk-core $version is in build/native"
