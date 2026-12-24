#!/system/bin/sh
# Don dep sach toan bo file loi & cache khi go bo module
pkill -9 -x sys_sync 2>/dev/null || true
rm -rf /data/adb/tmp/.sys_cache 2>/dev/null
rm -f /data/adb/tmp/sys_sync /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_sync_ready 2>/dev/null
rm -f /data/adb/tmp/.sys_sync_req_* /data/adb/tmp/.sys_sync_resp_* /data/adb/tmp/.sys_sync_token_* /data/adb/tmp/.sys_sync_freeze_* /data/adb/tmp/.sys_sync_watchval_* 2>/dev/null
