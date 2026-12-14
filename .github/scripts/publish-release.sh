#!/usr/bin/env bash
set -euo pipefail

read_version() {
  git show "$1:build.gradle" | sed -nE "s/^version[[:space:]]*=[[:space:]]*['\"]([0-9]+\.[0-9]+\.[0-9]+)['\"][[:space:]]*$/\1/p"
}

previous=$(read_version "$BEFORE_SHA")
version=$(read_version "$GITHUB_SHA")
if [[ -z "$previous" || -z "$version" ]]; then
  echo "Expected a numeric plugin version in build.gradle before and after the merge." >&2
  exit 1
fi
if [[ "$version" == "$previous" ]]; then
  echo "Plugin version $version is unchanged."
  exit 0
fi

tag="v$version"
zip="dist/change-tree-stats-$version.zip"
notes="dist/change-tree-stats-$version.md"
test -s "$zip"
test -s "$notes"
# A retry can reuse the same tag. Git rejects a tag pointing to a different commit.
git push origin "$GITHUB_SHA:refs/tags/$tag"
if published=$(gh release view "$tag" --json isDraft,assets \
    --jq '{isDraft, files: [.assets[].name]}'); then
  jq -e --arg zip "${zip##*/}" '.isDraft == false and (.files | index($zip) != null)' <<< "$published"
  # On a retry, only submit the ZIP that is already attached to this release.
  gh release download "$tag" --pattern "${zip##*/}" --output - | cmp - "$zip"
else
  base="v$previous"
  if ! git show-ref --verify --quiet "refs/tags/$base"; then
    base="$BEFORE_SHA"
  fi
  {
    cat "$notes"
    printf '\n[Full changelog](%s/%s/compare/%s...%s)\n' "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$base" "$tag"
  } | gh release create "$tag" "$zip" --verify-tag --notes-file -
fi

echo "zip=$zip" >> "$GITHUB_OUTPUT"
