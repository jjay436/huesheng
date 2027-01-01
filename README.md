# 汇声 · Huesheng

一个原生 Android 影视聚合客户端：**无广告、无登录、无上游品牌与站点信息**。纯 Java 手写 View，不用 AndroidX，界面按国内主流视频 App 的信息架构重做。

> 本仓库只发布**源码**，不提供安装包；也不包含任何上游站点地址、节点 IP 或签名材料。

## 功能

- 底栏 5 个入口，顺序固定：首页 / 发现 / 看啥片 / 直播 / 我的（**「我的」固定在最右**）
- 首页：品牌栏 + 搜索 + 10 个分类 tab（推荐 / Netflix / 短剧 / 电影 / 院线上新 / 剧集 / 韩剧 / 动漫 / 综艺纪录 / B站），tab 支持左右滑动切换
- 推荐页专题行**动态获取**：进 App 时按官网当期专题重新归类，不写死专题号；失败回落缓存
- 列表续加载：专题页真翻页（每页 48），短剧走「频道 + 搜索」多页链路，滑到底自动续
- 播放页：ExoPlayer（HLS/Progressive）+ 边下边存缓存，字幕 cue 自绘
  - 手势：左半屏上下=亮度、右半屏上下=音量、横滑=快进，单击显隐控制条、双击暂停
  - 线路：「线路·XX」胶囊在选集条左侧，原地换线路不跳页；**长按胶囊=并行测速**，按可用性与耗时排序列出
  - 故障自动切换：播放报错或取不到地址时，按线路顺序自动换下一条并原地续播，全试完才提示
  - 全屏按真实宽高比排版（适应/铺满），不会拉伸画面
- **直播**（底栏第 4 个入口「直播」，只放 IPTV 电视台；B 站直播在首页「B站」分类里，两者互不混排）
  - 频道来源是公开 m3u，内置多路镜像（jsDelivr / gh-proxy / ghproxy / 原址），手机直连 GitHub raw 不通也能取到
  - **多源合并**：同一频道在不同 m3u 里写法不一（CCTV1 / CCTV-1 / CCTV-1综合），按归一化频道号对齐成一串备用地址，IPv4 排前面、IPv6 排后面
  - **断源自动切备用**：某条地址 400/403/超时，自动换同频道的下一条继续播，全试完才提示
  - **可自定义源**：分组行末尾「源 +」随时增删 m3u 地址，保存即重拉；拉不到也不影响 App 启动（6 小时本地缓存兜底）
  - 直播模式：跳过站点解析直连播放，不挂边下边存缓存，隐藏选集与线路胶囊，进度条锁死
- **B 站直播**（首页顶部分类「B站」：分区胶囊 + 三列直播间宫格，封面上角显示在线人气）
  - 接入 B 站公开 web 直播接口（分区表 → 分区房间列表 → 播放地址），8 个热门分区共约 240 个房间
  - 播放地址按 HLS(ts) → fmp4 → flv 逐档回退，v2 接口取不到再走 v1 接口；直链约 6 小时过期，过期后播放页会自动重取一次再续播
  - 只做公开直播间，不涉及登录、付费、回放与番剧点播
  - 宫格封面走独立图片线程池，取播地址另开线程，房间多也不会把「点开就播」拖慢
- **起播提速**：缓冲窗口从默认「攒 2.5 秒起播」收紧到直播 0.8 秒 / 点播 2 秒；连接与读取超时按场景收紧（直播 8s/15s，点播 12s/20s），失败快速换源而不是干等
- 封面：上游真海报 + 本地磁盘缓存，重启保留
- 我的：观看历史、收藏（不含站点地址等上游信息）

## 构建

需要：JDK 17、Android SDK（`platforms/android-35` 与 build-tools：aapt2 / d8 / zipalign / apksigner）、Python 3（仅用于重打包）。

```bash
ANDROID_HOME=~/Android/Sdk \
JAVA_HOME=~/jdk17 \
QINGBO_KS=~/keys/release.jks QINGBO_KS_PASS='你的口令' QINGBO_KEY_ALIAS=release \
bash build.sh
```

产物：`qingbo.apk`（`out/` 为中间文件，均不入库）。

可选变量：

| 变量 | 说明 |
| --- | --- |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | SDK 根目录 |
| `JAVA_HOME` | JDK 17 |
| `QINGBO_BUILD_TOOLS` | build-tools 不在 `$ANDROID_HOME/build-tools` 时单独指定 |
| `QINGBO_KS` / `QINGBO_KS_PASS` / `QINGBO_KEY_ALIAS` | 签名材料，**必须在本地提供，仓库里没有** |

## 站点寻址

上游主机名与节点地址不在源码里明文出现：`src/com/jay/qingbo/Cfg.java` 保存编码后的字节串，运行期在 `Cfg.s()` 里还原（逐字节 `(KEY + 偏移)` 异或后 Base64）。要换站点只改 `Cfg`，不要在别处写死地址。

## 直播源

`Live.java` 里只放**公开维护的 m3u 地址**（GitHub 上的开源清单）与解析/合并/缓存逻辑，不含任何私有源、私有节点或签名材料。这类聚合清单由个人维护、随时可能失效，所以：

1. 同一份清单按「先快后慢」排几路镜像，能拿到哪条算哪条；
2. 频道按归一化频道号跨清单合并，一个频道对应多条地址；
3. 播不动就自动换下一条，用户的感受是「这台能看」而不是「换台失败」；
4. 真失效了就自己加源（App 内「源 +」）。

## B 站直播

`Bili.java` 只调 `api.live.bilibili.com` 上的公开 web 接口（分区表 / 分区房间列表 / 播放地址），请求头只带公开的浏览器 UA、Referer 和一枚进程内生成的随机设备标识 cookie，不含任何账号凭据、token 或签名材料。接口路径固定写在文件顶部的常量里，接口有变化时只需改那里。

## 目录

```
AndroidManifest.xml   清单（包名 com.jay.qingbo，minSdk 21 / targetSdk 34）
build.sh              构建脚本（工具链与签名全部走环境变量）
src/com/jay/qingbo/   Java 源码
  HomeActivity        首页（顶栏/分类 tab/专题行/续加载/发现页直播宫格/B站分区宫格）
  DetailActivity      详情页（线路胶囊 + 分集 + 收藏）
  PlayerActivity      播放页（线路胶囊、测速、故障自动切换、直播模式、手势、字幕）
  Live                直播源（多镜像拉取、m3u 解析、频道归一化合并、本地缓存、备用地址）
  Bili                B 站直播（分区/房间列表/播放地址解析、本地缓存、过期重取）
  Site                站点解析（列表/详情/专题索引/搜索翻页/地址解析）
  Net                 极简 HTTP（节点直连 + SNI/Host 手写 + 多落点重试）
  Cfg                 编码后的寻址常量
  Cache / Covers / FrameCover / Poster / PlayCache / Prefs / Ui / SwipeBox / SplashActivity
res/                  布局与 drawable（颜色统一走 Ui.*，不写死 hex）
assets/seed/          首屏离线快照（抓不到站点时兜底）
libs/                 ExoPlayer、Guava 等第三方二进制依赖
```

## 第三方组件

- AndroidX Media3 / ExoPlayer（Apache-2.0）
- Guava、failureaccess（Apache-2.0）
- annotation.jar（Apache-2.0）

## 说明

本项目仅用于个人学习 Android 客户端实现（手写 View、ExoPlayer 播放链路、HLS 缓存、线路容灾）。仓库不含任何影视内容，也不提供片源；使用时请自行确认内容来源的合法性。
