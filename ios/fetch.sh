#!/bin/sh
# Gets what the app is linked with: ONNX Runtime, and the shared Kotlin engine built for iPhone. Both at once.
set -e
cd "$(dirname "$0")"
VERSION=1.22.0
mkdir -p Vendor
if [ ! -d Vendor/onnxruntime.xcframework ]; then
  (curl -fsSL --retry 4 -o Vendor/ort.zip "https://download.onnxruntime.ai/pod-archive-onnxruntime-c-$VERSION.zip" &&
    shasum -a 256 Vendor/ort.zip && unzip -q -o Vendor/ort.zip -d Vendor && rm Vendor/ort.zip) &
  ORT=$!
fi
(cd engine && gradle --console=plain --parallel assembleAppyEngineReleaseXCFramework)
rm -rf Vendor/AppyEngine.xcframework
cp -R engine/build/XCFrameworks/release/AppyEngine.xcframework Vendor/
[ -z "$ORT" ] || wait "$ORT"
