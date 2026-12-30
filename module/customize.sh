SKIPUNZIP=0

ui_print "- Dang cai dat System Sync Core Engine..."

if [ "$ARCH" != "arm64" ]; then
    ui_print "! Canh bao: Engine toi uu hoa cho ARM64 (64-bit)."
    ui_print "! Kien truc may: $ARCH"
fi

# Chuan bi thu muc lam viec & cache cho Core Engine trong /data/adb/tmp
mkdir -p /data/adb/tmp /data/adb/tmp/.sys_cache 2>/dev/null
chmod 0755 /data/adb/tmp /data/adb/tmp/.sys_cache 2>/dev/null

# Copy binary sys_sync vao /data/adb/tmp/sys_sync
if [ -f "$MODPATH/system/bin/sys_sync" ]; then
    cp -f "$MODPATH/system/bin/sys_sync" /data/adb/tmp/sys_sync
    chmod 0755 /data/adb/tmp/sys_sync
    chown 0:0 /data/adb/tmp/sys_sync 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp /data/adb/tmp/sys_sync 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp /data/adb/tmp/sys_sync 2>/dev/null || true
    fi
    ui_print "- Da cai dat Core sys_sync vao /data/adb/tmp/"
fi

# Copy thu vien libtime_sync.so cho Speed Engine
if [ -f "$MODPATH/system/lib64/libtime_sync.so" ]; then
    cp -f "$MODPATH/system/lib64/libtime_sync.so" /data/adb/tmp/libtime_sync.so
    cp -f "$MODPATH/system/lib64/libtime_sync.so" /data/adb/tmp/.sys_cache/libclk.so
    chmod 0755 /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so
    chown 0:0 /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp/.sys_cache /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp/.sys_cache /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so 2>/dev/null || true
    fi
    ui_print "- Da cai dat Core libtime_sync.so vao /data/adb/tmp/"
fi

# Phan quyen thuc thi cho module system
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/bin/sys_sync" 0 0 0755
if [ -f "$MODPATH/system/lib64/libtime_sync.so" ]; then
    set_perm "$MODPATH/system/lib64/libtime_sync.so" 0 0 0755
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:system_lib_file:s0 "$MODPATH/system/lib64/libtime_sync.so" 2>/dev/null || \
        chcon u:object_r:system_file:s0 "$MODPATH/system/lib64/libtime_sync.so" 2>/dev/null || true
    fi
fi
if [ -f "$MODPATH/zygisk/arm64-v8a.so" ]; then
    set_perm "$MODPATH/zygisk/arm64-v8a.so" 0 0 0755
    ui_print "- Da cai dat Zygisk Module (Zygisk Next/APatch/KSU): zygisk/arm64-v8a.so"
fi
if [ -d "$MODPATH/webroot" ]; then
    set_perm_recursive "$MODPATH/webroot" 0 0 0755 0644
    ui_print "- Da cai dat WebUI: quan ly app muc tieu trong APatch/KernelSU"
fi
set_perm "$MODPATH/service.sh" 0 0 0755

echo "v3.0.0" > /data/adb/tmp/.sys_sync_ready
chmod 0644 /data/adb/tmp/.sys_sync_ready 2>/dev/null

ui_print "- Cai dat thanh cong System Sync Core Engine (Zygisk)!"
ui_print "- Hay mo app UI RamDaemon Overlay de dieu khien."
