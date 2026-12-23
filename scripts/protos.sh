#!/bin/sh
# Copies the protocol definitions the SDK uses from orcher-io/protos.
#
#   scripts/protos.sh <a checkout of orcher-io/protos>
set -eu
protos=${1:?the path of a checkout of orcher-io/protos}
cd "$(dirname "$0")/.."
for file in kernel host client; do
  cp "$protos/proto/$file.proto" proto/src/main/proto/
done
