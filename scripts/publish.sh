#!/usr/bin/env bash
# Signs the packages in build/staging and publishes them to Maven Central. A
# version there can never be changed or taken back, so it does nothing for one
# that is there. It builds nothing: `./gradlew
# publishAllPublicationsToStagingRepository` does, in a job without the secrets.
#
# It needs MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD (a user token),
# SIGNING_KEY (an armored private key) and SIGNING_KEY_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${MAVEN_CENTRAL_USERNAME:?}" "${MAVEN_CENTRAL_PASSWORD:?}" "${SIGNING_KEY:?}" "${SIGNING_KEY_PASSWORD:?}"
central=${CENTRAL_URL:-https://central.sonatype.com}
released=${RELEASED_URL:-https://repo1.maven.org/maven2}
version=$(sed -n 's/^version=//p' gradle.properties)

# is_published <package> <version>: whether Maven Central has it.
is_published() {
  local status
  status=$(curl -s -o /dev/null -w '%{http_code}' "$released/io/orcher/$1/$2/$1-$2.pom") || true
  case $status in
  200) ;;
  404) return 1 ;;
  *)
    echo "cannot tell whether $1 $2 is on Maven Central: HTTP $status" >&2
    exit 1
    ;;
  esac
}

if is_published orcher-sdk "$version"; then
  echo "$version is already on Maven Central."
  exit 0
fi

staging=build/staging
[ -d "$staging/io/orcher/orcher-sdk/$version" ] || {
  echo "$staging has no packages of $version" >&2
  exit 1
}

# The core library's packages have its version. They are nearly all of a
# release's size, which Maven Central limits by month, so each is sent once.
for package in "$staging"/io/orcher/orcher-native-*/; do
  name=$(basename "$package")
  for folder in "$package"*/; do
    if is_published "$name" "$(basename "$folder")"; then
      echo "$name $(basename "$folder") is already on Maven Central."
      rm -r "$package"
    fi
  done
done
find "$staging" -name 'maven-metadata*' -delete

# sign_all: puts a signature beside each file, in a key ring that is then removed.
sign_all() {
  local home keys file
  home=$(mktemp -d)
  trap 'gpgconf --homedir "$home" --kill gpg-agent; rm -rf "$home"' RETURN
  gpg --homedir "$home" --batch --quiet --import <<<"$SIGNING_KEY" || {
    echo "SIGNING_KEY is not an armored private key" >&2
    return 1
  }
  keys=$(gpg --homedir "$home" --batch --with-colons --list-secret-keys | grep -c '^sec') || true
  if [ "$keys" != 1 ]; then
    echo "SIGNING_KEY holds $keys private keys, and must hold one" >&2
    return 1
  fi
  while IFS= read -r -d '' file; do
    gpg --homedir "$home" --batch --yes --quiet --pinentry-mode loopback --passphrase-fd 3 \
      --armor --detach-sign --output "$file.asc" "$file" 3<<<"$SIGNING_KEY_PASSWORD" || {
      echo "SIGNING_KEY can't sign: SIGNING_KEY_PASSWORD is not its passphrase, or it has expired" >&2
      return 1
    }
  done < <(find "$staging/io" -type f \
    ! -name '*.asc' ! -name '*.md5' ! -name '*.sha1' ! -name '*.sha256' ! -name '*.sha512' -print0)
}
sign_all

rm -f build/bundle.zip
(cd "$staging" && zip -qr ../bundle.zip io)

# The token goes to curl through a file, so that it is in no process list.
token=$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_PASSWORD" | base64 | tr -d '\n')
call() { curl -sS --fail-with-body -K <(printf 'header = "Authorization: Bearer %s"\n' "$token") "$@"; }

id=$(call -F bundle=@build/bundle.zip "$central/api/v1/publisher/upload?name=orcher-$version&publishingType=AUTOMATIC")
echo "uploaded as deployment $id"
for _ in $(seq "${POLLS:-120}"); do
  answer=$(call -X POST "$central/api/v1/publisher/status?id=$id")
  case $(jq -r .deploymentState <<<"$answer") in
  PUBLISHED)
    echo "$version is published."
    exit 0
    ;;
  FAILED)
    echo "Maven Central refused it:" >&2
    jq .errors <<<"$answer" >&2
    exit 1
    ;;
  esac
  sleep "${POLL_SECONDS:-15}"
done
echo "deployment $id is not published yet. See $central/publishing/deployments" >&2
exit 1
