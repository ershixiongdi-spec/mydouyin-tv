# 追加到盒子的 /system/bin/install-recovery.sh 末尾（init 的 flash_recovery 服务每次开机都会跑它）
# 作用：开机拉起 b860_dnswatch.sh，带 pid 判重，不会越开越多

# --- MyDouyin: 网络 DNS 同步守护（换网络自动修 resolv.conf） ---
if [ -f /data/local/tmp/b860_dnswatch.pid ] && kill -0 `cat /data/local/tmp/b860_dnswatch.pid` 2>/dev/null; then
  log -t B860DNS "dnswatch already running"
else
  /system/bin/sh /system/bin/b860_dnswatch.sh >/dev/null 2>&1 &
  echo $! > /data/local/tmp/b860_dnswatch.pid
  log -t B860DNS "dnswatch started pid $!"
fi
