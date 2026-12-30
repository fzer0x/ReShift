#!/system/bin/sh

MODDIR="${0%/*}"
[ -z "$MODDIR" ] || [ "$MODDIR" = "." ] && MODDIR="/data/adb/modules/snakeloader_frida"

log_info() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] INFO: $1" >> "$LOG_FILE"
}

log_error() {
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] ERROR: $1" >> "$LOG_FILE"
}

# Wait for boot completion across Magisk, KernelSU, KSU Next & APatch
until [ "$(getprop sys.boot_completed)" = "1" ]; do
  sleep 3
done

until [ -d "/data/adb" ]; do
  sleep 2
done

CONFIG_FILE_STEALTH="/data/adb/reshift/config.sh"
CONFIG_FILE_LEGACY="/data/local/tmp/config.sh"

if [ -f "$CONFIG_FILE_STEALTH" ]; then
    . "$CONFIG_FILE_STEALTH"
elif [ -f "$CONFIG_FILE_LEGACY" ]; then
    . "$CONFIG_FILE_LEGACY"
fi

[ -z "$STEALTH_MODE" ] && STEALTH_MODE=0

if [ "$STEALTH_MODE" -eq 1 ]; then
    LOG_FILE="/data/adb/reshift/frida_boot.log"
    mkdir -p /data/adb/reshift
    mkdir -p /data/adb/reshift/scripts
    chmod 700 /data/adb/reshift
    chmod 700 /data/adb/reshift/scripts
    # Scrub legacy /data/local/tmp artifacts whenever Stealth Mode is active
    rm -f /data/local/tmp/frida-server /data/local/tmp/frida-inject /data/local/tmp/frida \
          /data/local/tmp/config.sh /data/local/tmp/frida_boot.log /data/local/tmp/script.js 2>/dev/null || true
else
    LOG_FILE="/data/local/tmp/frida_boot.log"
fi

echo "[$(date '+%Y-%m-%d %H:%M:%S')] --- ReShift Boot Service (Stealth: $STEALTH_MODE) ---" > "$LOG_FILE"

if [ "$STEALTH_MODE" -eq 1 ]; then
    log_info "Stealth Mode ACTIVE: Config loaded for $FRIDA_SERVER_NAME on port $FRIDA_PORT"
else
    [ -z "$FRIDA_SERVER_NAME" ] && FRIDA_SERVER_NAME="frida-server"
    [ -z "$FRIDA_PORT" ] && FRIDA_PORT=27042
    [ -z "$FRIDA_PATH" ] && FRIDA_PATH="/data/adb/reshift/frida-server"
    log_info "Stealth Mode INACTIVE: Using standard parameters ($FRIDA_SERVER_NAME:$FRIDA_PORT)"
fi

# Ensure runtime-managed binaries have valid permissions; only mirror to /data/local/tmp when Stealth Mode is OFF
for BIN in frida-server frida-inject frida; do
    if [ -f "/data/adb/reshift/$BIN" ]; then
        chmod 755 "/data/adb/reshift/$BIN"
        restorecon "/data/adb/reshift/$BIN" 2>/dev/null || true
        if [ "$STEALTH_MODE" -eq 0 ]; then
            if [ ! -f "/data/local/tmp/$BIN" ] || [ "/data/adb/reshift/$BIN" -nt "/data/local/tmp/$BIN" ]; then
                cp -f "/data/adb/reshift/$BIN" "/data/local/tmp/$BIN"
                chmod 755 "/data/local/tmp/$BIN"
                chown root:shell "/data/local/tmp/$BIN" 2>/dev/null || chown 0:2000 "/data/local/tmp/$BIN" 2>/dev/null
                restorecon "/data/local/tmp/$BIN" 2>/dev/null || true
                log_info "Synced $BIN from /data/adb/reshift/ to /data/local/tmp/$BIN"
            fi
        fi
    elif [ -f "$MODDIR/$BIN" ]; then
        if [ "$STEALTH_MODE" -eq 0 ]; then
            if [ ! -f "/data/local/tmp/$BIN" ] || [ "$MODDIR/$BIN" -nt "/data/local/tmp/$BIN" ]; then
                cp -f "$MODDIR/$BIN" "/data/local/tmp/$BIN"
                chmod 755 "/data/local/tmp/$BIN"
                chown root:shell "/data/local/tmp/$BIN" 2>/dev/null || chown 0:2000 "/data/local/tmp/$BIN" 2>/dev/null
                restorecon "/data/local/tmp/$BIN" 2>/dev/null || true
                log_info "Synced $BIN from module to /data/local/tmp/$BIN"
            fi
        else
            cp -f "$MODDIR/$BIN" "/data/adb/reshift/$BIN"
            chmod 755 "/data/adb/reshift/$BIN"
            restorecon "/data/adb/reshift/$BIN" 2>/dev/null || true
            log_info "Staged $BIN into /data/adb/reshift/$BIN (Stealth Mode)"
        fi
    fi
done

# Ensure frida CLI alias is present
if [ ! -f "/data/adb/reshift/frida" ] && [ -f "/data/adb/reshift/frida-inject" ]; then
    cp -f "/data/adb/reshift/frida-inject" "/data/adb/reshift/frida"
    chmod 755 "/data/adb/reshift/frida"
    restorecon "/data/adb/reshift/frida" 2>/dev/null || true
    log_info "Created CLI alias /data/adb/reshift/frida from frida-inject"
fi

check_binary() {
    local path=$1
    local name=$2
    if [ -f "$path" ]; then
        chmod 755 "$path"
        chown root:shell "$path" 2>/dev/null || chown 0:2000 "$path" 2>/dev/null
        restorecon "$path" 2>/dev/null || true
        log_info "$name verified at $path"
        return 0
    fi
    return 1
}

if ! check_binary "$FRIDA_PATH" "Server"; then
    log_error "Frida server not found at $FRIDA_PATH. Searching fallback paths..."
    for ALT_PATH in "/data/adb/reshift/frida-server" "/data/adb/reshift/$FRIDA_SERVER_NAME" "$MODDIR/frida-server" "/data/local/tmp/frida-server"; do
        if check_binary "$ALT_PATH" "Server fallback"; then
            FRIDA_PATH="$ALT_PATH"
            break
        fi
    done
    [ ! -f "$FRIDA_PATH" ] && log_error "FATAL: No Frida server binary found. Download via ReShift App Downloader." && exit 1
fi

CLI_PATH="/data/adb/reshift/frida"
if ! check_binary "$CLI_PATH" "Frida CLI"; then
    log_info "CLI binary not found at $CLI_PATH. Checking inject fallback..."
    CLI_PATH="/data/adb/reshift/frida-inject"
    if ! check_binary "$CLI_PATH" "CLI fallback"; then
        CLI_PATH="/data/local/tmp/frida"
        if ! check_binary "$CLI_PATH" "Local tmp CLI"; then
            log_info "No CLI binary found. Local RPC functionality will use JNI / direct attach."
        fi
    fi
fi

# Clean up existing instance if port is already bound or process is running
EXISTING_PID=$(pidof "$FRIDA_SERVER_NAME" 2>/dev/null || pgrep -x "$FRIDA_SERVER_NAME" 2>/dev/null)
if [ -n "$EXISTING_PID" ] || ss -tuln 2>/dev/null | grep -qE ":$FRIDA_PORT([^0-9]|$)" || netstat -tuln 2>/dev/null | grep -qE ":$FRIDA_PORT([^0-9]|$)"; then
    log_info "Port $FRIDA_PORT or $FRIDA_SERVER_NAME is active. Cleaning up existing instance..."
    if [ -n "$EXISTING_PID" ]; then
        log_info "Terminating previous instance (PID: $EXISTING_PID)..."
        kill -9 $EXISTING_PID 2>/dev/null || true
        sleep 1
    fi
fi

# Detect optional stability flags supported by this frida-server build:
# -P (--disable-preload): prevents Android 16+ SIGKILL during libandroid_runtime/codec2 preload
# -C (--ignore-crashes): prevents spawning orphan 'logcat -b crash -B' child processes
HELP_OUT=$("$FRIDA_PATH" --help 2>&1 || true)
EXTRA_FLAGS=""
echo "$HELP_OUT" | grep -q -- "--disable-preload" && EXTRA_FLAGS="$EXTRA_FLAGS -P"
echo "$HELP_OUT" | grep -q -- "--ignore-crashes" && EXTRA_FLAGS="$EXTRA_FLAGS -C"
echo "$HELP_OUT" | grep -q -- "--origin" && EXTRA_FLAGS="$EXTRA_FLAGS --origin=https://google.com"

log_info "Launching $FRIDA_SERVER_NAME on port $FRIDA_PORT (flags:$EXTRA_FLAGS)..."

setsid nohup "$FRIDA_PATH" $EXTRA_FLAGS -l 127.0.0.1:"$FRIDA_PORT" >> "$LOG_FILE" 2>&1 &

sleep 3
FINAL_PID=$(pidof "$FRIDA_SERVER_NAME" 2>/dev/null || pgrep -x "$FRIDA_SERVER_NAME" 2>/dev/null)
PORT_BOUND=0
if ss -tuln 2>/dev/null | grep -qE ":$FRIDA_PORT([^0-9]|$)" || netstat -tuln 2>/dev/null | grep -qE ":$FRIDA_PORT([^0-9]|$)"; then
    PORT_BOUND=1
fi

if [ -n "$FINAL_PID" ] && [ "$PORT_BOUND" -eq 1 ]; then
    log_info "Frida server running cleanly (PID $FINAL_PID, port $FRIDA_PORT LISTEN)"
elif [ -n "$FINAL_PID" ]; then
    log_info "Frida server running (PID $FINAL_PID), port $FRIDA_PORT check pending"
else
    log_error "Frida server exited prematurely after launch. Will be auto-spawned on demand by ReShift app."
fi
