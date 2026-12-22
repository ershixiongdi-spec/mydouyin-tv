#!/system/bin/sh
# MyDouyin 网络自适应守护：网络 DNS 一变就重写 /system/etc/resolv.conf
# 背景：Go 静态核心只认 /system/etc/resolv.conf，此文件是 ROM 出厂写死的，
#       换网络（DHCP 换网段）后系统不会更新它，导致所有平台 DNS 超时。
# 该脚本以 root 运行（开机由 /system/bin/install-recovery.sh 拉起），
# app 进程对 /system 是 EROFS，所以只能靠 root 侧改。
LOG=/data/local/tmp/b860_dns.log
LAST=""
while true; do
  D1=`getprop net.dns1`
  D2=`getprop net.dns2`
  [ -z "$D1" ] && D1=`getprop dhcp.eth0.dns1`
  [ -z "$D1" ] && D1=`getprop dhcp.wlan0.dns1`
  [ -z "$D2" ] && D2=`getprop dhcp.eth0.dns2`
  [ -z "$D2" ] && D2=`getprop dhcp.wlan0.dns2`
  KEY="$D1|$D2"
  if [ "$KEY" != "$LAST" ]; then
    mount -o remount,rw /system 2>/dev/null
    {
      [ -n "$D1" ] && echo "nameserver $D1"
      [ -n "$D2" ] && echo "nameserver $D2"
      echo "nameserver 223.5.5.5"
      echo "nameserver 119.29.29.29"
    } > /system/etc/resolv.conf
    chmod 666 /system/etc/resolv.conf
    echo "`date` -> $D1 $D2" >> $LOG
    log -t B860DNS "resolv.conf -> $D1 $D2"
    LAST="$KEY"
  fi
  sleep 15
done
