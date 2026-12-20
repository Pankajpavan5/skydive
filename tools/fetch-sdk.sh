#!/bin/sh
# Fetch the Android platform jar (API 35) used to compile and link the app.
# No system install: the file lands in .tools/ inside this repo.
set -eu
cd "$(dirname "$0")/.."
mkdir -p .tools
cd .tools
if [ -f android.jar ]; then
    echo "android.jar already here"
    exit 0
fi
curl -fsSL -O https://dl.google.com/android/repository/platform-35_r02.zip
unzip -o -q platform-35_r02.zip android-35/android.jar
mv android-35/android.jar .
rm -rf android-35 platform-35_r02.zip
echo "android.jar ready"
