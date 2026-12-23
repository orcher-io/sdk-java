#!/usr/bin/env bash
# Signs the packages and publishes them to Maven Central. A version there can
# never be changed or taken back, so it does nothing for one that is there.
#
# It needs MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD (a user token),
# SIGNING_KEY (an armored private key) and SIGNING_KEY_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${MAVEN_CENTRAL_USERNAME:?}" "${MAVEN_CENTRAL_PASSWORD:?}" "${SIGNING_KEY:?}" "${SIGNING_KEY_PASSWORD:?}"
central=${CENTRAL_URL:-https://central.sonatype.com}
released=${RELEASED_URL:-https://repo1.maven.org/maven2}
version=$(sed -n 's/^version=//p' gradle.properties)

status=$(curl -s -o /dev/null -w '%{http_code}' "$released/io/orcher/orcher-sdk/$version/orcher-sdk-$version.pom")
case $status in
200)
  echo "$version is already on Maven Central."
  exit 0
  ;;
404) ;;
*)
  echo "cannot tell whether $version is on Maven Central: HTTP $status" >&2
  exit 1
  ;;
esac

# A key that can't sign is found here, rather than by Maven Central.
check_key() {
  local home keys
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
  gpg --homedir "$home" --batch --quiet --pinentry-mode loopback --passphrase-fd 3 \
    --detach-sign --output "$home/signature" gradle.properties 3<<<"$SIGNING_KEY_PASSWORD" || {
    echo "SIGNING_KEY can't sign: SIGNING_KEY_PASSWORD is not its passphrase, or it has expired" >&2
    return 1
  }
}
check_key

rm -rf build/staging build/bundle.zip
./gradlew publishAllPublicationsToStagingRepository
# Without the core library in the packages, no program could run on them.
if ! compgen -G "build/staging/io/orcher/orcher-native-*/$version/*.jar" >/dev/null; then
  echo "the packages of the core library are missing" >&2
  exit 1
fi
(cd build/staging && find . -name 'maven-metadata*' -delete && zip -qr ../bundle.zip io)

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
