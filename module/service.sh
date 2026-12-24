#!/system/bin/sh
MODDIR=${0%/*}

# Cho Android khoi dong hoan tat
until [ "$(getprop sys.boot_completed)" = "1" ]; do
    sleep 2
done

# Dam bao thu muc /data/adb/tmp san sang
mkdir -p /data/adb/tmp 2>/dev/null
chmod 0755 /data/adb/tmp 2>/dev/null

# Dong bo binary sys_sync tu module sang /data/adb/tmp
if [ -f "$MODDIR/system/bin/sys_sync" ]; then
    cp -f "$MODDIR/system/bin/sys_sync" /data/adb/tmp/sys_sync
    chmod 0755 /data/adb/tmp/sys_sync
    chown 0:0 /data/adb/tmp/sys_sync 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp/sys_sync 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp/sys_sync 2>/dev/null || true
    fi
fi

# Don dep cac file tam hoac token cu tu lan khoi dong truoc
rm -f /data/adb/tmp/.sys_sync_req_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_resp_* 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_token_* 2>/dev/null

# Ghi log san sang
echo "System Sync Engine ready in /data/adb/tmp" > /data/adb/tmp/.sys_sync_ready
