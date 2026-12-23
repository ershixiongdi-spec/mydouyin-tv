# mydouyin-tv

把 [MyDouyin](https://github.com/margbug01/MyDouyin)（jumu-tv 系列）搬到 **Android 4.4.2 / armeabi-v7a** 的老电视盒子上——
典型机器：**中兴 ZXV10 B860AV2.1（魅盒2）**，1G 内存，系统只有 API 19，装不上官方的 TV 客户端（minSdk 24）。

思路很简单：
官方 TV 版的核心能力在 Go 里（`internal/core`），已经暴露成一套 REST（`/api/v1/modes`、`/feed`、`/detail`、`/play`…）。
所以这里把核心编成**纯静态 Linux/ARM 进程**塞进 APK，App 启动它、读它打印的端口和 token，
界面全部用 API 19 能跑的 View 重写。系统里没有 WebView、没有 ExoPlayer、没有 HEVC 支持，也照样能用。

## 下载即装

到 [Releases](https://github.com/ershixiongdi-spec/mydouyin-tv/releases) 下 `mydouyin.apk`，或：

```bash
adb connect 10.0.6.23:5555
adb install -r mydouyin.apk     # 包名 com.b860.tv2，应用名 MyDouyin
```

装前建议先校验，避免代理/镜像改包：

```bash
curl -LO https://github.com/ershixiongdi-spec/mydouyin-tv/releases/download/v0.3.33-box/SHA256SUMS
curl -LO https://github.com/ershixiongdi-spec/mydouyin-tv/releases/download/v0.3.33-box/mydouyin.apk
sha256sum -c SHA256SUMS
```

`v0.3.33-box` 的 apk：12,972,626 字节，SHA-256 `f377cb03f26254f166c9699d7e247cc6cb05844e812dde661e6d3cc9b25a1a4e`

> 旧版（v0.3.32）两处改动：① **网格只能看第一屏**——翻页挂在 GridView 的 OnItemSelected 上，而焦点被格子抢走后回调永不触发；现改为自管 `gridIdx` 状态机，走到最后一排按 ↓ 自动拉下一页并把光标挪到新行（抖音 8→38、红果 18→35 实测）；② 换网络后所有平台刷不出内容（resolv.conf 里是旧 DNS），App 侧 `DnsSync` + 盒子 root 守护 `b860_dnswatch.sh` 双保险。详见 `docs/使用说明.md`。

> 本版（v0.3.33）三处改动：① **顶栏压住节目**——顶栏改成固定 76dp 加 1px 分隔线，网格顶部留 12dp 并且 `clipToPadding=true`，滚动时半截海报不会再画到菜单栏底下；② 卡片高度不再写死 210dp，改由海报+标题自己撑，去掉每张卡底部那截多余的黑；③ 加上 `snapRowToTop()`，按一下就把当前行贴齐网格顶。12 个平台逐个截图核对过，顶栏高度与留白一致。上一版的网格翻页（自管 `gridIdx`）和 DNS 自愈都在。详见 `docs/使用说明.md`。

## 遥控器操作

| 位置 | 按键 | 效果 |
|---|---|---|
| 顶部栏目行 | ← → | 逐个栏目移动，光标移动到哪一格就在哪一格显示高亮 |
| 顶部栏目行 | 确定 | 切到该栏目；光标在左上平台按钮（`MYDOUYIN`）上时 = 打开平台菜单 |
| 顶部栏目行 | ↓ | 进卡片网格（网格为空则留在栏目行） |
| 卡片网格 | ← → | 同一排内逐个移动 |
| 卡片网格 | ↑（顶行） / 返回 | 回到栏目行，定位在当前栏目 |
| 卡片网格 | ↓（最后一排） | 自动加载下一页并把光标挪到新行 |
| 栏目行最左 | ← | 回到平台按钮，再按确定换平台 |

## 能力

- 12 个模式统一入口：抖音 / B站 / 红果短剧 / 人人视频 / YouTube / TikTok / 聚合直播 / 番茄小说 / 喜马拉雅 / TVBox 影视 / 懂片帝 / 微信读书
- 遥控器操作：平台 ▾ 菜单、栏目横排、卡片网格（滚到边自动加载下一页）、选集、阅读页翻章
- 视频走 MediaPlayer + 本地转发代理（`LocalProxy`），由代理负责 https、Referer、Cookie、Range/206
- 文字模式（番茄、微信读书）走独立的阅读页，拿 `/api/v1/modes/{mode}/chapter` 的正文分段渲染

## 目录

```
app/                      Android 工程（纯 javac + d8，不用 Gradle，API 19 可编）
  AndroidManifest.xml
  build-local.ps1         本地构建脚本（aapt2 + javac + d8 + apksigner）
  src/com/b860/tv2/
    Bridge.java           解包并启动核心、等 "BRIDGE {json}"、发 HTTP
    MainActivity.java     平台菜单 / 栏目 / 网格 / 选集
    PlayerActivity.java   MediaPlayer 播放页
    ReaderActivity.java   番茄、微信读书的正文阅读
    LocalProxy.java       带 Referer/Range 的本地转发（4.4 处理不了 https）
    ImageLoader.java      封面加载
    Tls.java              内置根证书 + TLS1.2
core-bridge/
  tvbridged-main.go       核心的独立入口（= 上游 cmd/tvbridged/main.go 全文）
  probe-main.go           编译探针：只 import 内部包、main 空实现，用来验证交叉编译链
  patch-vs-upstream-v0.3.30.diff
                          相对上游 tag v0.3.30 的**完整**改动（可直接 git apply）
docs/
  使用说明.md             实测状态、踩过的坑、排障
```

## 构建

1. 核心（在 MyDouyin 仓库里，交叉编译成 static musl）：

```bash
git clone https://github.com/margbug01/MyDouyin && cd MyDouyin
git checkout v0.3.30
git apply <this repo>/core-bridge/patch-vs-upstream-v0.3.30.diff   # 只新增 2 个文件，不改上游任何代码
CGO_ENABLED=1 GOOS=linux GOARCH=arm GOARM=7 \
CC="zig cc -target arm-linux-musleabihf" \
go build -trimpath -ldflags "-s -w -linkmode external -extldflags -static" -o tvbridged ./cmd/tvbridged
cp tvbridged <this repo>/app/assets/tvbridged
```

> 必须用 `-linkmode external -extldflags -static`：核心间接依赖 `purego`，
> 纯 Go 编译出来的产物带 `/lib/ld-linux.so.3` 解释器，Android 上直接 `No such file or directory`。
> 静态 musl 没有系统根证书，所以入口里 import 了 `golang.org/x/crypto/x509roots/fallback`。

2. APK：

```powershell
pwsh -File app/build-local.ps1
```

需要 build-tools 的 `aapt2 / d8 / zipalign / apksigner`、JDK 17、`android.jar`(API 19)，路径在脚本顶部改。

## 几个必须知道的坑

- **核心会变孤儿**：`am force-stop` 只杀 App 不杀子进程。入口里用 ppid 轮询做了自杀看门狗，否则反复启停会在 1G 的盒子上堆出好几个 30MB 的进程。
- **HEVC 1080P 会卡**：4.4 的 MediaPlayer 对 HEVC 支持很差，播放请求要带 `maxHeight:720`。
- **DNS 过滤会让整个平台变空**：例如红果的 `log5-applog-lq.fqnovel.com` 被局域网 DNS 解析成 `0.0.0.0` 时，核心连不上，列表直接空。
- **截屏全绿不代表没画面**：这类盒子的 `screencap` 抓不到视频硬件层，判播放状态请看 `adb shell dumpsys media.player | grep cur_state`。
- **平台限制**：TikTok 需要 WebView 网页签名（核心返回 `need_companion`）；TVBox 要看片得先加片源订阅；聚合直播的「关注」类栏目本地无数据时为空。

## 说明

本仓库只包含"让老盒子能跑"的那部分胶水代码（Java 界面 + 核心入口 + 构建脚本），
平台解析逻辑全部来自上游 MyDouyin，本身不含任何内容源，仅供学习研究。

**改动范围（重要）**：相对上游 `margbug01/MyDouyin` 的 tag `v0.3.30`，核心侧**只新增了 2 个文件、
没有修改任何上游代码**——`cmd/tvbridged/main.go`（独立进程入口）和 `cmd/probe/main.go`（编译探针）。
完整改动见 `core-bridge/patch-vs-upstream-v0.3.30.diff`，已在干净的 v0.3.30 源码上 `git apply --check` 验证通过。
`go.mod` 也不需要改：`golang.org/x/crypto/x509roots/fallback` 上游本来就依赖。