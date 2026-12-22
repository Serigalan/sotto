#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Fetches Signal's wire format from a release of Signal-Android, unchanged. Usage: protos/update.sh v8.39.5
set -e
tag=${1:?name a release tag of signalapp/Signal-Android}
cd "$(dirname "$0")"
base=https://raw.githubusercontent.com/signalapp/Signal-Android/$tag
service=lib/libsignal-service/src/main/protowire
for file in $service/SignalService.proto $service/Groups.proto $service/StorageService.proto $service/Provisioning.proto \
  core/util-jvm/src/main/protowire/DeviceName.proto lib/archive/src/main/protowire/Backup.proto \
  lib/archive/src/main/protowire/LocalArchive.proto; do
  curl -fsS -o "src/main/proto/$(basename "$file")" "$base/$file"
done
curl -fsS -o LICENSE "$base/LICENSE"
echo "$tag" > VERSION
