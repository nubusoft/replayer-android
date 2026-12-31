#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
# Publishes a release's folder (docs/release.md) on GitHub, in the repository of data/Releases.kt. There is no way back: installed apps offer
# it at once.
#   tools/publish.sh <folder>
# The folder has the APK, the source archive, SOURCES.tsv, their SHA256SUMS and release-notes.md. The tag goes on the commit that the source
# archive was made from, which has to be pushed already. The release is a draft, which nobody else sees, until every file is there with its
# size and SHA-256. Then it is published, and looked at as anybody would, without signing in.
# The token is the one in the environment variable GH_TOKEN, from nowhere else. It is never printed, nor given to a program as an argument or
# in its environment. If this stops half way, delete the draft on the releases page and run it again.
# Also under `bash -x`, which would print the token.
{ set +x; } 2>/dev/null
set -euo pipefail
token=${GH_TOKEN:-}; export -n token; unset GH_TOKEN
root=$(cd "$(dirname "$0")/.." && pwd)
[ $# = 1 ] || { sed -n 4,12p "$0"; exit 2; }
folder=$(cd "$1" && pwd)
stop() { echo "$*" >&2; exit 1; }
home=$(grep -oE '"https://github\.com/[A-Za-z0-9-]+/[A-Za-z0-9._-]+"' "$root/app/src/main/java/com/nubusoft/replayer/data/Releases.kt" | tr -d '"')
[[ $home =~ ^https://[^[:space:]]+$ ]] || stop "data/Releases.kt doesn't say one repository"
api=https://api.github.com/repos/${home#https://github.com/}; uploads=https://uploads.github.com/repos/${home#https://github.com/}
[[ $token =~ ^[A-Za-z0-9_]+$ ]] || stop "GH_TOKEN has no token"

source=$(cd "$folder" && ls replayer-*-source.tar.gz); version=${source#replayer-}; version=${version%-source.tar.gz}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || stop "one source archive is expected, of a version like 1.2.3"
package=$(cd "$folder" && ls ./*.apk); package=${package#./}
[ "$package" = "replayer-$version.apk" ] || stop "one package of $version is expected"
# It reads only the beginning, so gzip is cut off.
commit=$(gzip -dc "$folder/$source" 2>/dev/null | git get-tar-commit-id || true)
[[ $commit =~ ^[0-9a-f]{40}$ ]] || stop "the source archive doesn't say its commit"
(cd "$folder" && shasum -a 256 -c --quiet SHA256SUMS) || stop "the folder isn't what its SHA256SUMS says"
for file in SOURCES.tsv "$package" "$source"; do grep -qF "  $file" "$folder/SHA256SUMS" || stop "SHA256SUMS lacks $file"; done
grep -qx -- '<!-- es -->' "$folder/release-notes.md" && grep -qx -- '<!-- en -->' "$folder/release-notes.md" || stop "the notes lack a language"

work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
mkdir "$work/in"; unzip -q "$folder/$package" -d "$work/in/apk"; tar -xzf "$folder/$source" -C "$work/in"
! grep -rqaF -e "$HOME/" "$work/in" "$folder/SOURCES.tsv" "$folder/release-notes.md" || stop "the path of a home folder is in the files"
# call <method> <address> [more for curl]: the answer goes to $work/answer, and its status to $status.
call() {
  local method=$1 url=$2; shift 2
  # Through a pipe: a here-string would write the token to a file. -q: nothing of the user's own settings for curl, which could print it.
  status=$(printf 'header = "Authorization: Bearer %s"' "$token" | curl -q -sS --proto =https --max-time 900 -K - -X "$method" \
    -H 'Accept: application/vnd.github+json' -H 'X-GitHub-Api-Version: 2022-11-28' -o "$work/answer" -w '%{http_code}' "$@" "$url") || status=000
}
read_answer() { python3 -I -c "import json,sys; a=json.load(open(sys.argv[1])); $1" "$work/answer" "${@:2}"; }

call GET "$api/git/commits/$commit"; [ "$status" = 200 ] || stop "the commit $commit isn't on GitHub ($status): push it first"
# A tag that is there already would be used as it is, whatever its commit.
call GET "$api/git/ref/tags/v$version"; [ "$status" = 404 ] || stop "there is already a tag v$version, or it can't be known ($status)"
call GET "$api/releases?per_page=100"; [ "$status" = 200 ] || stop "the releases can't be read ($status)"
read_answer 'sys.exit(any(r["tag_name"] == sys.argv[2] for r in a))' "v$version" || stop "there is already a release or a draft of v$version"

python3 -I - "$version" "$commit" "$folder/release-notes.md" > "$work/new.json" <<'PY'
import json, sys
version, commit, notes = sys.argv[1:]
print(json.dumps({'tag_name': f'v{version}', 'target_commitish': commit, 'name': f'Replayer {version}', 'body': open(notes, encoding='utf-8').read(),
                  'draft': True, 'prerelease': False}))
PY
call POST "$api/releases" -H 'Content-Type: application/json' --data-binary "@$work/new.json"
[ "$status" = 201 ] || stop "no draft was made ($status)"
id=$(read_answer 'print(int(a["id"]))'); echo "draft $id of v$version on $commit"

# What was sent may be there although the server said that it failed.
clear_away() {
  call GET "$api/releases/$id"; [ "$status" = 200 ] || return 0
  local old
  for old in $(read_answer '[print(int(f["id"])) for f in a["assets"] if f["name"] == sys.argv[2]]' "$1"); do call DELETE "$api/releases/assets/$old"; done
}
files() { (cd "$folder" && ls | grep -vx release-notes.md); }
while IFS= read -r file; do
  name=$(python3 -I -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$file")
  for wait in 5 15 30 60 0; do
    call POST "$uploads/releases/$id/assets?name=$name" -H 'Content-Type: application/octet-stream' --data-binary "@$folder/$file"
    [[ $status = 000 || $status = 5* ]] || break
    [ "$wait" != 0 ] || break
    echo "$file: $status, once more in $wait s"; sleep "$wait"; clear_away "$file"
  done
  [ "$status" = 201 ] || stop "$file wasn't taken ($status). The draft $id stays, unpublished"
  echo "$file"
done < <(files)

there() { read_answer '[print(f["size"], f["digest"], f["name"]) for f in a["assets"]]' | LC_ALL=C sort; }
here=$(files | while IFS= read -r file; do
  echo "$(wc -c < "$folder/$file" | tr -d ' ') sha256:$(shasum -a 256 < "$folder/$file" | cut -d' ' -f1) $file"
done | LC_ALL=C sort)
call GET "$api/releases/$id"; [ "$status" = 200 ] || stop "the draft $id can't be read ($status)"
[ "$(there)" = "$here" ] || stop "the draft $id doesn't have what the folder has. It stays, unpublished"
call PATCH "$api/releases/$id" -H 'Content-Type: application/json' --data-binary '{"draft": false, "make_latest": "true"}'
[ "$status" = 200 ] || stop "the draft $id wasn't published ($status)"
unset token
echo "published: $home/releases/tag/v$version"

# As the app does it: no account, and only from the addresses that it takes.
get() { curl -q -sSfL --proto =https --proto-redir =https --retry 4 --max-time 900 -o "$work/$2" "$1"; }
for wait in 5 15 30 0; do
  # It may take a moment to say so. What it answered to the publishing isn't what anybody gets.
  rm -f "$work/answer"
  get "$api/releases/latest" answer && [ "$(read_answer 'print(a["tag_name"])')" = "v$version" ] && break
  [ "$wait" != 0 ] || break
  sleep "$wait"
done
[ -s "$work/answer" ] && [ "$(read_answer 'print(a["tag_name"])')" = "v$version" ] || stop "PUBLISHED, but the server gives another release as the latest"
[ "$(there)" = "$here" ] || stop "PUBLISHED, but its files aren't those of the folder"
at=$home/releases/download/v$version
read_answer 'sys.exit(not any(f["browser_download_url"].lower() == sys.argv[2].lower() for f in a["assets"]))' "$at/$package" ||
  stop "PUBLISHED, but the package isn't where the app looks for it"
get "$at/$package" "$package"; get "$at/SHA256SUMS" SHA256SUMS
cmp -s "$work/SHA256SUMS" "$folder/SHA256SUMS" || stop "PUBLISHED, but SHA256SUMS is another"
(cd "$work" && grep -F "  $package" SHA256SUMS | shasum -a 256 -c -) || stop "PUBLISHED, but the package isn't what SHA256SUMS says"
echo "anybody can download it, and it is right"
