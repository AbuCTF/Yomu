#!/usr/bin/env bash
# Builds a release of the newest commit and puts it on GitHub as a draft. Nobody else sees a draft, and publishing it is a step of its own.
#
#     scripts/release.sh [notes.md]
#
# Without notes of your own they are the lines of all commits since the last release. It needs Java, the Android SDK, gh, and the
# folder signing/ with the key. GRADLE can name another Gradle than the one of the repo.
set -euo pipefail
stop() { echo "$*" >&2; exit 1; }
if [ $# -gt 0 ]; then
    [ -f "$1" ] || stop "There is no file $1"
    set -- "$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
fi
cd "$(dirname "$0")/.."
[ -n "${ANDROID_HOME:-}" ] || stop "ANDROID_HOME has to name the folder of the Android SDK"

tag="v$(sed -n 's/^val version = "\(.*\)"$/\1/p' app/build.gradle.kts)"
commit=$(git rev-parse HEAD)
[ "$(git log -1 --format=%s)" = "$tag" ] || stop "The newest commit isn't $tag"
[ -z "$(git status --porcelain -- app comic engine gradle source-api sources '*.kts' gradle.properties SECURITY.md)" ] || stop "There are changes that are in no commit"
git fetch -q --tags origin main
[ "$commit" = "$(git rev-parse origin/main)" ] || stop "$tag isn't the newest commit on GitHub"
[ "$(gh run list --workflow ci.yml --commit "$commit" --json conclusion --jq '.[0].conclusion')" = success ] || stop "The tests of $tag aren't green on GitHub"
[ -f signing/keystore.properties ] || stop "The key is missing, see CONTRIBUTING.md"
last=$(gh release list --exclude-drafts --limit 1 --json tagName --jq '.[].tagName')
[ "$last" != "$tag" ] || stop "$tag is out already"
[ -z "$(gh release list --json tagName,isDraft --jq ".[] | select(.isDraft and .tagName == \"$tag\") | .tagName")" ] || stop "There is a draft of $tag. Delete it first: gh release delete $tag"

"${GRADLE:-./gradlew}" :app:assembleRelease --console=plain

out=build/release/$tag
mkdir -p "$out"
apk="$out/Yomu-${tag#v}.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"

# Android takes an update only from the same key, so a release with another one must never leave this computer.
signer=$(ls "$ANDROID_HOME"/build-tools/*/lib/apksigner.jar | tail -1)
print=$("${JAVA_HOME:+$JAVA_HOME/bin/}java" -jar "$signer" verify --print-certs "$apk" | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)
[ -n "$print" ] && grep -q "$print" SECURITY.md || stop "This isn't signed with the key that SECURITY.md names: ${print:-no signature}"
sum=$(command -v sha256sum || echo "shasum -a 256")
(cd "$out" && $sum "${apk##*/}" > SHA256SUMS)

notes=${1:-$out/notes.md}
[ $# -gt 0 ] || {
    echo "## $tag"
    echo
    git log --format=%b "${last:+$last..}$commit" | sed '/^[[:space:]]*$/d'
    [ -z "$last" ] || printf '\nFull changelog: https://github.com/AbuCTF/Yomu/compare/%s...%s\n' "$last" "$tag"
} > "$notes"

gh release create "$tag" --draft --target "$commit" --title "$tag" --notes-file "$notes" "$apk" "$out/SHA256SUMS"
echo "To publish it: gh release edit $tag --draft=false --latest"
