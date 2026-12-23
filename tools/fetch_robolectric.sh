#!/bin/bash
# Puts the Android files that the UI tests need where Robolectric looks for them.
# Robolectric downloads them itself otherwise, without a retry, and Maven Central sometimes refuses with error 429.
# Update the version and the checksums together with Robolectric or the @Config(sdk) of the tests.
set -euo pipefail
name=android-all-instrumented
version=14-robolectric-10818077-i7
declare -A sums=(
  [jar]=7cdc0b1306e7865f1acd25a363073149654caee5b8e278c5ae37ff4724185724eff39f0b0111800b521e640bb28698d9d2e655134a801569a0f07470e7b5f455
  [pom]=fb97a3028bb1eb4c4b3d1ab9c23c8b6b245842139f76194afc16afe002a212c2f93baff400a83cb6f35e525d0753e5b13aeda172fbdf0f628b25d21aa4a065d6
)
path=org/robolectric/$name/$version
dir=$HOME/.m2/repository/$path
mkdir -p "$dir"

valid() { [ -f "$1" ] && echo "$2  $1" | sha512sum --check --status; }

for type in pom jar; do
  file=$dir/$name-$version.$type
  sum=${sums[$type]}
  for attempt in 1 2 3 4; do
    valid "$file" "$sum" && break
    # Google's official mirror of Maven Central comes first, as it has no such limit.
    for repo in https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2; do
      curl -fsSL --connect-timeout 20 --max-time 240 -o "$file.part" "$repo/$path/$name-$version.$type" || continue
      valid "$file.part" "$sum" && mv "$file.part" "$file" && break
    done
    valid "$file" "$sum" || sleep $((attempt * 10))
  done
  valid "$file" "$sum" || { echo "Could not download $name-$version.$type"; exit 1; }
  printf %s "$sum" > "$file.sha512"
  echo "Ready: $name-$version.$type"
done
