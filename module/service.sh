#!/system/bin/sh
MODDIR=${0%/*}

# Cho Android khoi dong hoan tat
until [ "$(getprop sys.boot_completed)" = "1" ]; do
    sleep 2
done

# Dam bao thu muc /data/adb/tmp & cache san sang
mkdir -p /data/adb/tmp /data/adb/tmp/.sys_cache 2>/dev/null
chmod 0755 /data/adb/tmp /data/adb/tmp/.sys_cache 2>/dev/null

# Dong bo binary core sys_sync tu module sang /data/adb/tmp
if [ -f "$MODDIR/system/bin/sys_sync" ]; then
    cp -f "$MODDIR/system/bin/sys_sync" /data/adb/tmp/sys_sync
    chmod 0755 /data/adb/tmp/sys_sync
    chown 0:0 /data/adb/tmp/sys_sync 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp /data/adb/tmp/sys_sync 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp /data/adb/tmp/sys_sync 2>/dev/null || true
    fi
fi

# Dong bo thu vien core libtime_sync.so sang /data/adb/tmp
if [ -f "$MODDIR/system/lib64/libtime_sync.so" ]; then
    cp -f "$MODDIR/system/lib64/libtime_sync.so" /data/adb/tmp/libtime_sync.so
    cp -f "$MODDIR/system/lib64/libtime_sync.so" /data/adb/tmp/.sys_cache/libclk.so
    chmod 0755 /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so
    chown 0:0 /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp/.sys_cache /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp/.sys_cache /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null || true
    fi
fi

# Don dep cac file tam hoac token cu tu lan khoi dong truoc
rm -f /data/adb/tmp/.sys_sync_req_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_resp_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_token_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_freeze_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_watchval_* 2>/dev/null

# Ghi log san sang kem phien ban module
MOD_VER=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1)
echo "${MOD_VER:-v2.1.0}" > /data/adb/tmp/.sys_sync_ready
chmod 0644 /data/adb/tmp/.sys_sync_ready 2>/dev/null
