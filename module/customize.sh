SKIPUNZIP=0

ui_print "- Dang cai dat System Sync Engine..."

# Kiem tra kien truc thiet bi
if [ "$ARCH" != "arm64" ]; then
    ui_print "! Canh bao: Engine toi uu hoa cho ARM64 (64-bit)."
    ui_print "! Kien truc may: $ARCH"
fi

# Chuan bi thu muc lam viec trong /data/adb/tmp
mkdir -p /data/adb/tmp 2>/dev/null
chmod 0755 /data/adb/tmp 2>/dev/null

# Copy binary vao /data/adb/tmp/sys_sync de app overlay goi truc tiep
if [ -f "$MODPATH/system/bin/sys_sync" ]; then
    cp -f "$MODPATH/system/bin/sys_sync" /data/adb/tmp/sys_sync
    chmod 0755 /data/adb/tmp/sys_sync
    chown 0:0 /data/adb/tmp/sys_sync 2>/dev/null
    if command -v chcon >/dev/null 2>&1; then
        chcon u:object_r:magisk_file:s0 /data/adb/tmp/sys_sync 2>/dev/null || \
        chcon u:object_r:system_file:s0 /data/adb/tmp/sys_sync 2>/dev/null || true
    fi
    ui_print "- Da cai dat sys_sync vao /data/adb/tmp/"
fi

# Phan quyen thuc thi cho module system
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/system/bin/sys_sync" 0 0 0755
if [ -f "$MODPATH/system/lib64/libtime_sync.so" ]; then
    set_perm "$MODPATH/system/lib64/libtime_sync.so" 0 0 0644
fi
set_perm "$MODPATH/service.sh" 0 0 0755

ui_print "- Cai dat thanh cong System Sync Engine!"
ui_print "- Module tuong thich: APatch / KernelSU / Magisk."
