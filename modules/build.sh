#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?}" "${MODULE_KEY:?}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
android="$ANDROID_HOME/platforms/android-36/android.jar"
for lib in documentfile/documentfile/1.0.1/documentfile-1.0.1 core/core/1.13.1/core-1.13.1; do
    curl -fsSL "https://dl.google.com/dl/android/maven2/androidx/$lib.aar" -o "$work/lib.aar"
    unzip -p "$work/lib.aar" classes.jar > "$work/${lib##*/}.jar"
done
mkdir "$work/libs"
for dep in net/lingala/zip4j/zip4j/2.11.5/zip4j-2.11.5 org/apache/commons/commons-compress/1.27.1/commons-compress-1.27.1 org/tukaani/xz/1.10/xz-1.10 commons-io/commons-io/2.16.1/commons-io-2.16.1 org/apache/commons/commons-lang3/3.16.0/commons-lang3-3.16.0 commons-codec/commons-codec/1.17.1/commons-codec-1.17.1; do
    curl -fsSL "https://repo.maven.apache.org/maven2/$dep.jar" -o "$work/libs/${dep##*/}.jar"
done
javac --release 17 -cp "$android:$work/*" -d "$work/api" app/src/main/java/dev/fast/files/ModuleTool.java
for id in storage archives; do
    libs=()
    if [[ $id == archives ]]; then libs=("$work"/libs/*.jar); fi
    mkdir "$work/$id"
    javac --release 17 -cp "$android:$work/*:$work/api:$work/libs/*" -d "$work/$id" modules/"$id"/ToolActivity.java
    jar cf "$work/input.jar" -C "$work/$id" .
    "$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 30 --lib "$android" --classpath "$work/api" --classpath "$work/documentfile-1.0.1.jar" --output "$work/$id" "$work/input.jar" "${libs[@]}"
    test ! -e "$work/$id/classes2.dex"
    version=$(cat modules/"$id"/version)
    printf 'PIX1\n%s\n%s\n' "$id" "$version" > "$work/data"
    cat "$work/$id/classes.dex" >> "$work/data"
    openssl dgst -sha256 -sign "$MODULE_KEY" -out "$work/signature" "$work/data"
    cat "$work/signature" "$work/data" > "modules/$id.pixmodule"
done
