#!/usr/bin/env bash
# Builds the app with Google's SDK tools and Java only: no Gradle, no other downloads.
# Usage: ANDROID_HOME=<sdk> tools/build.sh testing|production [version code]
# The test app is signed with app/test-only.keystore, or the file in OPENAIR_TEST_KEYSTORE. That key is not in the
# repository. An app signed with another key cannot be installed over the last one, so a new key is made only when
# OPENAIR_NEW_TEST_KEY=1 is set.
# The production app comes out unsigned unless OPENAIR_KEYSTORE, OPENAIR_KEY_ALIAS and OPENAIR_KEY_PASSWORD are set.
set -euo pipefail
cd "$(dirname "$0")/.."
stage=${1:?testing or production}; code=${2:-13}; name=0.13
testkey=${OPENAIR_TEST_KEYSTORE:-app/test-only.keystore}; testpass=${OPENAIR_TEST_KEY_PASSWORD:-openair-test}
if [ "$stage" = testing ] && [ ! -f "$testkey" ]; then
    if [ "${OPENAIR_NEW_TEST_KEY:-}" != 1 ]; then echo "The test key $testkey is missing. Put it there, or set OPENAIR_NEW_TEST_KEY=1 to make a new one. The phone's old test app then has to be removed first, with its data."; exit 3; fi
    keytool -genkeypair -keystore "$testkey" -storepass "$testpass" -keypass "$testpass" -alias test -dname "CN=OpenAir test only" -keyalg RSA -keysize 2048 -validity 10000 -storetype PKCS12
fi
bt=$ANDROID_HOME/build-tools/36.0.0; lib=$ANDROID_HOME/platforms/android-36/android.jar
pkg=com.timidlly.openair; id=$pkg; testing=false
if [ "$stage" = testing ]; then id=$pkg.test; name=$name-test; testing=true; elif [ "$stage" != production ]; then echo "testing or production"; exit 2; fi
out=build/$stage; mkdir -p build; rm -rf "build/$stage"; mkdir -p "$out"/{res,gen/com/timidlly/openair,classes,dex}

# Gradle normally puts the package in the manifest and takes the tools: hints out.
sed -e "s|<manifest |<manifest package=\"$pkg\" |" -e 's| xmlns:tools="[^"]*"||' -e 's|tools:[A-Za-z]*="[^"]*"||' -e "s|[$]{applicationId}|$id|" app/src/main/AndroidManifest.xml > "$out/AndroidManifest.xml"
cat > "$out/gen/com/timidlly/openair/BuildConfig.java" <<J
package $pkg;
public final class BuildConfig {
    public static final boolean TESTING = Boolean.parseBoolean("$testing");
    public static final String VERSION_NAME = "$name";
    public static final String APPLICATION_ID = "$id";
}
J
"$bt/aapt2" compile --dir app/src/main/res -o "$out/res/main.zip"
over=()
if [ -d "app/src/$stage/res" ]; then "$bt/aapt2" compile --dir "app/src/$stage/res" -o "$out/res/over.zip"; over=(-R "$out/res/over.zip"); fi
"$bt/aapt2" link -o "$out/base.apk" -I "$lib" --manifest "$out/AndroidManifest.xml" --java "$out/gen" -A app/src/main/assets --auto-add-overlay \
    --rename-manifest-package "$id" --min-sdk-version 30 --target-sdk-version 36 --version-code "$code" --version-name "$name" "$out/res/main.zip" "${over[@]}"
find app/src/main/java core/src "$out/gen" -name '*.java' > "$out/sources"
javac --release 17 -Xlint:deprecation -encoding UTF-8 -cp "$lib" -d "$out/classes" "@$out/sources"
(cd "$out/classes" && jar cf ../classes.jar .)
"$bt/d8" --release --min-api 30 --lib "$lib" --output "$out/dex" "$out/classes.jar"
cp "$out/base.apk" "$out/full.apk"
python3 -I -c 'import sys,zipfile,glob,os
z=zipfile.ZipFile(sys.argv[1],"a",zipfile.ZIP_DEFLATED)
for f in sorted(glob.glob(sys.argv[2]+"/*.dex")): z.write(f,os.path.basename(f))
z.close()' "$out/full.apk" "$out/dex"
"$bt/zipalign" -P 16 -f 4 "$out/full.apk" "$out/aligned.apk"
apk=build/openair-$stage.apk
if [ "$stage" = testing ]; then
    "$bt/apksigner" sign --ks "$testkey" --ks-pass "pass:$testpass" --ks-key-alias test --out "$apk" "$out/aligned.apk"
elif [ -n "${OPENAIR_KEYSTORE:-}" ]; then
    "$bt/apksigner" sign --ks "$OPENAIR_KEYSTORE" --ks-pass env:OPENAIR_KEY_PASSWORD --ks-key-alias "$OPENAIR_KEY_ALIAS" --out "$apk" "$out/aligned.apk"
else
    cp "$out/aligned.apk" "$apk"; echo "Not signed: no production key was given."
fi
[ -n "${OPENAIR_KEYSTORE:-}" ] || [ "$stage" = testing ] && "$bt/apksigner" verify --min-sdk-version 30 --verbose "$apk" | sed -n 1,5p
"$bt/aapt2" dump badging "$apk" | sed -n 1,3p
sha256sum "$apk"
