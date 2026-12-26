#!/bin/sh
# Gets what the app is linked with: ONNX Runtime, and the shared Kotlin engine built for iPhone. Both at once.
set -e
cd "$(dirname "$0")"
VERSION=1.22.0
mkdir -p Vendor
if [ ! -d Vendor/onnxruntime.xcframework ]; then
  # Microsoft's own package, checked against the hash it had when it was chosen.
  (curl -fsSL --retry 4 -o Vendor/ort.zip "https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/$VERSION/microsoft.ml.onnxruntime.$VERSION.nupkg" &&
    echo "d571e63a2329baacb713f441e65ad75284de354db6e1ac435fe4bebbb417986a  Vendor/ort.zip" | shasum -a 256 -c &&
    unzip -q -o -j Vendor/ort.zip runtimes/ios/native/onnxruntime.xcframework.zip -d Vendor &&
    unzip -q -o Vendor/onnxruntime.xcframework.zip -d Vendor &&
    cp -R Vendor/onnxruntime.xcframework/ios-arm64/onnxruntime.framework/Headers Vendor/ &&
    rm Vendor/ort.zip Vendor/onnxruntime.xcframework.zip) &
  ORT=$!
fi
(cd engine && gradle --console=plain --parallel assembleAppyEngineReleaseXCFramework)
rm -rf Vendor/AppyEngine.xcframework
cp -R engine/build/XCFrameworks/release/AppyEngine.xcframework Vendor/
[ -z "$ORT" ] || wait "$ORT"
