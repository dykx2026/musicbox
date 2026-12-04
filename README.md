# 音乐盒（MusicBox）

一个**只用来听歌**的安卓本地播放器，Rust 写播放/音频处理核心，Java 写界面。
从 OPlayer 的功能结构出发重做，砍掉了视频播放、图片浏览这些用不上的东西，
补上了原始版本没有的：多歌单、音轨提取、人声分离、降噪、在线链接解析。

- 包名：`com.dfy.rustplayer`
- 最低系统：Android 8.0（API 26），目标 API 34
- APK 体积：约 143 MB（其中 125 MB 是两个 ONNX 模型权重）
- 许可：MIT（第三方组件见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)）
- 使用手册：[`使用说明.md`](使用说明.md)

## 直接下载

不想自己编译：到 [**Releases**](https://github.com/dykx2026/musicbox/releases) 下 `musicbox.apk`
（约 143 MB，已内含两个模型，装上就能用）。

```bat
adb install musicbox.apk
```

---

## 功能

### 本地播放

- 曲库扫描基于 MediaStore，会过滤掉游戏语音包、系统提示音、加密容器（`.mgg` / `.mflac` / `.qmc`）
- 六种排序：默认 / 首字母（中文按拼音）/ 修改时间 / 文件大小 / 时长 / 歌手
- 三种播放模式：列表循环 / 单曲循环 / 随机播放，选择会持久化
- 前台服务 + MediaSession：锁屏、通知栏三键、耳机线控
- 播放页参照 QQ 音乐的布局：大唱片、进度、五键控制、可上拉的详情面板
- 底部播放条**点一下或上滑**都能展开详情

### 歌单

多个独立歌单，往任意歌单加分曲互不干扰。歌曲用「id 优先、路径兜底」的 key 定位，
**队列增删后不会串歌**。

### 音轨提取（视频 → 音频）

| 输入 | 输出 |
|---|---|
| MP4 / MOV / MKV / WEBM / 3GP / TS / M4A / AAC / FLAC / OGG / WAV / MP3 / AMR | MP3（jump3r）、M4A（AAC）、AAC（ADTS）、WAV |

- **m3u8（HLS）**：自动选最高码率子清单，支持 AES-128 分片；`EXT-X-MAP`（fMP4）与
  SAMPLE-AES 会明确拒绝并说明原因
- 自定义保存目录（SAF 持久授权）、自定义文件名、自定义封面（写入 ID3v2.3 APIC 帧）
- 可选「转完删除源文件」

### 音频处理（三档 + 音效）

播放详情页可以直接对当前歌曲处理后另存为新文件，**原文件不动**，可随时取消。

| 档位 | 算法 | 说明 |
|---|---|---|
| 去噪 | 自写谱减 + 三道门 | 风扇/空调/电流声这类稳态噪声有效（实测 8~19 dB），干净素材完全不动 |
| 只留人声 | MDX-Net `Voc_FT`（ONNX） | 输出按 ITU-R BS.1770 校到 -16 LUFS |
| 只留背景 | MDX-Net `Inst_HQ_4`（ONNX） | 校到 -14 LUFS |

音效是系统 `AudioEffect.Equalizer` 的 5 段映射（受硬件频点限制，见「已知限制」）。

### 在线链接解析

贴链接直接取音频流播放。**全部为自研 HTTP 解析，不依赖 yt-dlp 之类的第三方组件。**

| 平台 | 支持形态 | 状态 |
|---|---|---|
| B站 | 视频页 / `b23.tv` / `bili2233.cn` 等短链 / 裸 BV 号 / av 号 / m 站 / 多 P / 夹在文字里 | ✅ 实测通过（25 条链接矩阵） |
| 快手 | 作品页、手机 H5 页 | ✅ 实测通过（试图文作品会明确报错） |
| 小红书 | `xhslink` 短链 / `explore` 笔记页 | ⚠️ 需要 Cookie（未登录一律被风控拦） |
| 直链 | mp4 / mp3 / m3u8 | ✅ |
| YouTube | 所有形态 | ❌ 需要先科学上网（仅提示，不做假承诺） |
| 微信视频号 | 所有形态 | ❌ 不可行，见下 |

**视频号为什么不行**：视频号播放页依赖微信内置浏览器独有的 `window.xweb` 运行时对象，
普通浏览器 / WebView 拿不到数据通道；官方网页版只开放给电脑浏览器，且登录二维码
用「同一台手机存图进相册再扫」会被微信风控拦截，必须第二台设备。QQ 内置浏览器也不行
（不是微信登录态，也没有那个运行时）。这个结论有实测依据，不是没试。

---

## 构建

### 依赖

| 需要 | 说明 |
|---|---|
| JDK 17 | javac / jar / keytool |
| Android build-tools 34.x | aapt2 / d8 / zipalign / apksigner |
| `android.jar`（platform 34） | 编译期 |
| Android NDK r26d+ | 交叉编译 Rust 核心 |
| Rust（rustup） | host 用 `stable-x86_64-pc-windows-gnu`，目标 `aarch64-linux-android` + `armv7-linux-androideabi` + `x86_64-linux-android` |
| MinGW-w64（w64devkit） | 只有 Windows 上跑电脑端测试需要 |
| Python 3 | 构建辅助脚本（无第三方包） |

大文件（模型、ONNX Runtime、jump3r）不在仓库里，见 [`models/README.md`](models/README.md)。

### 步骤

```bat
:: 1. 配置本机路径
copy local.properties.example local.properties
notepad local.properties

:: 2. 放好三个外部依赖
::    deps\jump3r-1.0.5.jar
::    deps\onnxruntime-android-1.19.2.aar
::    app\assets\mdx\UVR-MDX-NET-Voc_FT.onnx
::    app\assets\mdx\UVR-MDX-NET-Inst_HQ_4.onnx

:: 3. 跑测试（不需要手机）
test_all.bat

:: 4. 构建 APK -> build\musicbox.apk
build_apk.bat
```

`build_apk.bat` 会自动：
1. 跑静态审计（`tools/check_java.py`，专抓 javac 放行但真机必崩的 API 误用）
2. 编译三个 ABI 的 Rust 核心（`build_core.bat`）
3. 解包 ONNX Runtime AAR
4. aapt2 → javac → d8 → 塞 dex → 塞 .so → zipalign → 签名

**构建是可复现的**：同样的输入，产出的 APK 字节级一致。

### 只改代码不改资源时

```bat
check_compile.bat    :: 只做 javac，快速看语法错误
```

---

## 测试

`test_all.bat` 一条命令跑完 8 步，**全程不需要手机**：

| 步骤 | 内容 |
|---|---|
| 1 | Rust 逻辑单测（播放列表 / 歌单 / 队列 / JSON / 降噪 / STFT） |
| 2 | 响度（BS.1770 积分响度 + 真峰值，13 项断言） |
| 3 | Java 静态审计（17 项规则，防「编译过、装机崩」） |
| 4 | 队列下标 / 歌曲定位回归（「点 A 播 B」那个 bug，14 项） |
| 5 | 错误文案翻译（10 项） |
| 6 | 文件头格式嗅探（20 项，含「mp4 被 CDN 标成 text/plain」） |
| 7 | 编译全部源码 + 在线音源离线用例 |
| 8 | 全平台链接矩阵（25 条真实链接） |

> 第 7、8 步会先重新编译再测。**这很重要**：之前这两步读的是旧字节码，
> 改完代码照样报绿，是假绿。现在每次都会重新编译。

---

## 目录结构

```
core/                Rust 核心（零第三方依赖）
  src/lib.rs           JNI 入口
  src/state.rs         队列 / 歌单 / 播放模式状态机
  src/fx.rs            降噪（谱减 + 三道门）、人声分离的 DSP 主体
  src/jni_table.rs     手写 JNI 函数表（不依赖 jni crate）
  src/jsonlite.rs      极简 JSON
  tests/               Rust 单测
app/
  AndroidManifest.xml
  java/com/dfy/rustplayer/
    MainActivity.java  主界面（4 个 tab）
    NowPanel.java      播放详情面板
    PlayerService.java 前台服务 + MediaSession + 均衡器
    Converter.java     音轨提取（多格式输出、降噪、封面、删除源）
    MdxCore.java       MDX 推理（混合基 FFT + STFT + ONNX Runtime）
    NetSource.java     在线解析（B站 / 快手 / 小红书 / 直链）
  res/drawable/        图标（vector）
hosttest/            电脑端测试工程（Rust + Java 混合）
tools/               构建辅助 Python 脚本
models/README.md     模型下载说明
```

---

## 已知限制

1. **音效只有 5 段**。系统 `AudioEffect.Equalizer` 的频点和段数由机型硬件决定，
   代码只能把预设曲线映射过去。部分机型这 5 段甚至不生效 —— 要真正任意频点/Q 值，
   必须在 Rust 侧接管整条输出链路，工作量翻倍。
2. **MDX 分离慢**。一首 4 分钟的歌约 3~5 分钟（PC 上一个 chunk 推理要 2.8 s，
   手机 CPU 更慢）。试过 INT8 量化，实测输出误差 200%+，做不了。
3. **降噪有上限**。谱减算法到 8~11 dB 基本到底，继续压只会出现"水面感"的振铃。
4. **小红书要 Cookie**，且在风控严格时仍然可能失败。
5. **YouTube 只给提示**。集成过 `rusty_ytdl`（能交叉编译），但它会带来 ~8 MB/架构的
   JS 引擎，而目标网络环境根本连不上 YouTube，等于白占体积，所以没集成。
6. **`.ape` / `.dsf` / `.dff` 不进曲库** —— 安卓系统解码器不支持，收进来点了也放不出。

---

## 许可

MIT。第三方组件（ONNX Runtime、jump3r、MDX 模型、org.json）各自的许可与分发义务
见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

特别提醒：**jump3r 是 LGPL-2.1**。若要商业分发或单协议分发，可以移除它并放弃 MP3 输出，
剩下 M4A / AAC / WAV 完全不依赖它。
