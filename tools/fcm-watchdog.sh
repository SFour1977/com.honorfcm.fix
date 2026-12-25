#!/system/bin/sh
# fcm-watchdog.sh — FCM(mtalk) 看门狗（手动/无模块时用）
#
# 1.0.12 起模块内已经有等价功能（system_server 里的 Watchdog：探测 + 长连接状态 +
# 可选的失败自动切网），正常情况下不需要再跑这个脚本。
# 保留它的用途：
#   · 还没装模块 / 不想开 LSPosed，只想临时盯一下链路；
#   · 排障时想用 root shell 独立验证 svc 切网是否有效。
#
# 作用：定期探测 mtalk 是否可达；连续失败达到阈值时切一次网络（Wi-Fi 或移动数据）；
#       连续切换多次仍失败则「熔断」，不再切换，只低频探测；恢复后自动回到正常节奏。
#
# 用法（临时 root）：
#   su -c "mkdir -p /data/local/tmp"
#   su -c "cp /sdcard/Download/fcm-watchdog.sh /data/local/tmp/ && chmod 755 /data/local/tmp/fcm-watchdog.sh"
#   su -c "nohup sh /data/local/tmp/fcm-watchdog.sh >/dev/null 2>&1 &"
#
# 查看日志：
#   su -c "tail -f /data/local/tmp/fcm-watchdog.log"
#
# 停止：
#   su -c "kill $(cat /data/local/tmp/fcm-watchdog.pid)"
#
# 注意：切换网络会短暂断网 3 秒；关机/软重启后脚本会停止，需要重新启动。

LOG=/data/local/tmp/fcm-watchdog.log
PIDFILE=/data/local/tmp/fcm-watchdog.pid

INTERVAL=600        # 正常探测间隔（秒）
COOLDOWN=1800       # 熔断后的被动探测间隔（秒）
FAIL_THRESHOLD=2    # 连续失败几次才触发切换
MAX_TOGGLES=3       # 连续切换几次仍失败 -> 熔断
LOG_MAX=1048576     # 日志超过 1MB 时清空

FAIL=0
TOGGLES=0

log() {
  echo "$(date '+%F %T') $*" >> "$LOG"
}

# 单实例
if [ -f "$PIDFILE" ]; then
  OLD=$(cat "$PIDFILE" 2>/dev/null)
  if [ -n "$OLD" ] && kill -0 "$OLD" 2>/dev/null; then
    echo "already running: $OLD"
    exit 0
  fi
fi
echo $$ > "$PIDFILE"
trap 'rm -f "$PIDFILE"' EXIT INT TERM

# 探测：ping 或 TCP 连接（5228 / 443）任一成功即视为可达
probe() {
  ping -c 1 -W 3 mtalk.google.com >/dev/null 2>&1 && return 0
  nc -w 3 mtalk.google.com 5228 </dev/null >/dev/null 2>&1 && return 0
  nc -w 3 mtalk.google.com 443  </dev/null >/dev/null 2>&1 && return 0
  return 1
}

on_wifi() {
  dumpsys connectivity 2>/dev/null | grep -m1 "Active default network" | grep -qi wifi
}

toggle() {
  if on_wifi; then
    log "toggle: Wi-Fi"
    svc wifi disable
    sleep 3
    svc wifi enable
  else
    log "toggle: mobile data"
    svc data disable
    sleep 3
    svc data enable
  fi
  # 兜底：如果 svc 没生效，用飞行模式快速重置（一般不需要）
  # cmd connectivity airplane-mode enable; sleep 3; cmd connectivity airplane-mode disable
}

rotate_log() {
  if [ -f "$LOG" ]; then
    SIZE=$(wc -c < "$LOG" 2>/dev/null)
    if [ "${SIZE:-0}" -gt "$LOG_MAX" ]; then
      : > "$LOG"
    fi
  fi
}

log "watchdog started (interval=${INTERVAL}s, threshold=$FAIL_THRESHOLD, max=$MAX_TOGGLES)"

while true; do
  rotate_log

  if probe; then
    if [ "$TOGGLES" -gt 0 ] || [ "$FAIL" -gt 0 ]; then
      log "recovered, counters reset"
    fi
    FAIL=0
    TOGGLES=0
    SLEEP=$INTERVAL
  else
    FAIL=$((FAIL + 1))
    log "probe failed ($FAIL/$FAIL_THRESHOLD), toggles=$TOGGLES"

    if [ "$TOGGLES" -ge "$MAX_TOGGLES" ]; then
      # 熔断：不再切换，低频探测，等网络自己恢复
      log "fuse blown: $MAX_TOGGLES toggles without recovery, passive mode (${COOLDOWN}s)"
      SLEEP=$COOLDOWN
    elif [ "$FAIL" -ge "$FAIL_THRESHOLD" ]; then
      toggle
      TOGGLES=$((TOGGLES + 1))
      FAIL=0
      sleep 20
      SLEEP=$INTERVAL
    else
      SLEEP=$INTERVAL
    fi
  fi

  sleep "$SLEEP"
done
