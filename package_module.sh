#!/bin/bash
set -e
cd "$(dirname "$0")"

echo "Dong bo binary tu build release..."
mkdir -p module/system/bin module/system/lib64
if [ -f app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/arm64-v8a/libsys_sync.so ]; then
    cp -f app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/arm64-v8a/libsys_sync.so module/system/bin/sys_sync
    cp -f app/build/intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out/lib/arm64-v8a/libtime_sync.so module/system/lib64/libtime_sync.so
fi

chmod 0755 module/system/bin/sys_sync module/customize.sh module/service.sh 2>/dev/null || true

OUTPUT_ZIP="sys_sync_module_apatch.zip"
rm -f "$OUTPUT_ZIP"
(cd module && zip -r -9 "../$OUTPUT_ZIP" ./*)

echo "Dong goi thanh cong: $OUTPUT_ZIP"
ls -lh "$OUTPUT_ZIP"
