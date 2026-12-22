# 盒子里程碑改动：开机自动跟随网络 DNS

适用机型：中兴 ZXV10 B860AV2.1（Android 4.4.2 / armeabi-v7a），adbd 以 root 运行、无 `su`

## 为什么需要这一层

- MyDouyin 的核心 `tvbridged` 是纯静态 Go 程序，解析域名**只读** `/system/etc/resolv.conf`；
- 这个文件是 ROM 出厂写死的，系统 DHCP 换了网段**不会**改写它；
- 于是盒子换网络后，所有平台一起 DNS 超时，表现为「App 打得开、里面一个应用都连不上网」。

实测报错（核心 `/api/v1/modes/{mode}/feed` 的 message 原文）：

```
lookup mobile.ximalaya.com on 10.0.0.21:53: read udp 192.168.45.35:xxxxx->10.0.0.21:53: i/o timeout
```

App 内 `DnsSync` 会尝试直接写这个文件，但这台机器上 **app 进程写 /system 报 EROFS**（`open failed: EROFS`，root shell 却是 rw），
所以真正兜底的是这里的 root 守护。

## 装法

```sh
adb connect 192.168.45.35:5555
adb shell "mount -o remount,rw /system"

# 1) 守护脚本
adb push b860_dnswatch.sh /data/local/tmp/b860_dnswatch.sh
adb shell "cp /data/local/tmp/b860_dnswatch.sh /system/bin/b860_dnswatch.sh; chmod 755 /system/bin/b860_dnswatch.sh"

# 2) 挂到开机钩子（init 的 flash_recovery 服务每次开机执行该脚本）
adb push install-recovery-append.sh /data/local/tmp/hook.txt
adb shell "cat /data/local/tmp/hook.txt >> /system/bin/install-recovery.sh"

# 3) 立刻生效（不必重启）
adb shell "sh /system/bin/b860_dnswatch.sh >/dev/null 2>&1 & echo \$! > /data/local/tmp/b860_dnswatch.pid"
```

## 它做什么

每 15 秒读一次 `net.dns1` / `net.dns2`（取不到回落 `dhcp.eth0.dns1`、`dhcp.wlan0.dns1`），
发现值变化就 `mount -o remount,rw /system` 后重写：

```
nameserver <当前网络 DNS>
nameserver <当前备用 DNS>
nameserver 223.5.5.5
nameserver 119.29.29.29
```

公共 DNS 常驻最后两行：换到任何一个网络，就算 DHCP 还没派下来，解析也不会全灭。
核心会**热重读**该文件，改完不用重启 App。

## 验证

```sh
adb shell "cat /system/etc/resolv.conf"        # 应有当前网关 + 223.5.5.5
adb shell "cat /data/local/tmp/b860_dns.log"   # 每次变更一行时间戳 + DNS
adb logcat -d -s B860DNS:*                     # 同上
adb shell "setprop net.dns1 10.0.0.99"         # 模拟换网，20 秒内文件会自动跟着改
```

本机实测记录（2026-12-22）：

```
Thu Jan  1 08:00:06 CST 1970 ->            # 开机时 DHCP 还没派 DNS，只写公共 DNS
Tue Dec 22 20:41:44 CST 2026 -> 192.168.45.2   # DHCP 就绪后自动补上网关 DNS
Tue Dec 22 20:42:14 CST 2026 -> 10.0.0.99     # 手动模拟换网，15 秒内跟随
```

## 其它已经落在盒子上的改动

- `/system/etc/hosts`：保留 `183.36.42.104 log5-applog-lq.fqnovel.com`（旧网络 DNS 曾把这个红果日志域名解析成 0.0.0.0）
- `/system/bin/install-recovery.sh`：还挂着 `b860_start_home.sh`（开机拉起 HaloTV 桌面）
- `/system/etc/resolv.conf` 权限 666，方便排查时直接改
