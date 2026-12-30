#!/system/bin/sh

MODDIR="${0%/*}"
[ -z "$MODDIR" ] || [ "$MODDIR" = "." ] && MODDIR="/data/adb/modules/snakeloader_frida"

mkdir -p /data/adb/reshift/scripts
chmod 700 /data/adb/reshift
chmod 700 /data/adb/reshift/scripts
restorecon -R /data/adb/reshift 2>/dev/null || true

# Load Stealth Mode configuration if present
STEALTH_MODE=0
if [ -f "/data/adb/reshift/config.sh" ]; then
    . "/data/adb/reshift/config.sh"
fi
[ -z "$STEALTH_MODE" ] && STEALTH_MODE=0

# Always guarantee valid zygisk_config.json exists
if [ ! -f /data/adb/reshift/zygisk_config.json ]; then
    echo '{"enabled":false,"apps":[],"globalScriptId":null}' > /data/adb/reshift/zygisk_config.json
    chmod 600 /data/adb/reshift/zygisk_config.json
    restorecon /data/adb/reshift/zygisk_config.json 2>/dev/null || true
fi

if [ "$STEALTH_MODE" -eq 1 ]; then
    # Never leak Frida binaries into world-visible /data/local/tmp when Stealth Mode is active
    rm -f /data/local/tmp/frida-server /data/local/tmp/frida-inject /data/local/tmp/frida \
          /data/local/tmp/config.sh /data/local/tmp/frida_boot.log /data/local/tmp/script.js 2>/dev/null || true
    for BIN in frida-server frida-inject frida; do
        if [ -f "$MODDIR/$BIN" ] && { [ ! -f "/data/adb/reshift/$BIN" ] || [ "$MODDIR/$BIN" -nt "/data/adb/reshift/$BIN" ]; }; then
            cp -f "$MODDIR/$BIN" "/data/adb/reshift/$BIN"
            chmod 755 "/data/adb/reshift/$BIN"
            restorecon "/data/adb/reshift/$BIN" 2>/dev/null || true
        fi
    done
else
    # Sync temp binaries with module and ensure valid permissions & SELinux contexts
    for BIN in frida-server frida-inject frida; do
        if [ -f "$MODDIR/$BIN" ]; then
            if [ ! -f "/data/local/tmp/$BIN" ] || [ "$MODDIR/$BIN" -nt "/data/local/tmp/$BIN" ]; then
                cp -f "$MODDIR/$BIN" "/data/local/tmp/$BIN"
            fi
        fi
        if [ -f "/data/local/tmp/$BIN" ]; then
            chmod 755 "/data/local/tmp/$BIN"
            chown root:shell "/data/local/tmp/$BIN" 2>/dev/null || chown 0:2000 "/data/local/tmp/$BIN" 2>/dev/null
            restorecon "/data/local/tmp/$BIN" 2>/dev/null || true
        fi
    done
fi
