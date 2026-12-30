#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Downloads into the folder $1 the source archives that a release's SOURCES.tsv points to (docs/release.md) and checks each against release-sources.tsv.
# What is there already is only checked.
set -eu
list="$(cd "$(dirname "$0")" && pwd)/release-sources.tsv"
mkdir -p "$1"
cd "$1"
while IFS="$(printf '\t')" read -r sum name url; do
    [ -f "$name" ] || { curl -fsSL --proto '=https' --proto-redir '=https' --retry 2 -o "$name.part" "$url" && mv "$name.part" "$name"; }
    echo "$sum  $name" | shasum -a 256 -c -
done < "$list"
