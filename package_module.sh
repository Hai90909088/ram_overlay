#!/bin/bash
set -e
cd "$(dirname "$0")"

echo "Dong bo binary tu build release..."
mkdir -p module/system/bin module/system/lib64
NATIVE_DIR=""
for cand in \
    app/build/generated/jniLibs/arm64-v8a \
    android-app/app/build/generated/jniLibs/arm64-v8a \
    app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/arm64-v8a \
    android-app/app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/arm64-v8a; do
    if [ -f "$cand/libsys_sync.so" ]; then
        NATIVE_DIR="$cand"
        break
    fi
done
if [ -n "$NATIVE_DIR" ]; then
    cp -f "$NATIVE_DIR/libsys_sync.so" module/system/bin/sys_sync
    cp -f "$NATIVE_DIR/libtime_sync.so" module/system/lib64/libtime_sync.so
    mkdir -p module/zygisk
    if [ -f "$NATIVE_DIR/libzygisk_module.so" ]; then
        cp -f "$NATIVE_DIR/libzygisk_module.so" module/zygisk/arm64-v8a.so
        chmod 0755 module/zygisk/arm64-v8a.so 2>/dev/null || true
    fi
fi

chmod 0755 module/system/bin/sys_sync module/customize.sh module/service.sh module/uninstall.sh 2>/dev/null || true

OUTPUT_ZIP="sys_sync_module_apatch.zip"
rm -f "$OUTPUT_ZIP"
(cd module && zip -r -9 "../$OUTPUT_ZIP" ./*)

echo "Dong goi thanh cong: $OUTPUT_ZIP"
ls -lh "$OUTPUT_ZIP"
