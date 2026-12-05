# 音乐盒（MusicBox）

一个**只用来听歌**的播放器，安卓端和 Windows 电脑版共用同一套 Rust 音频核心，Java 写界面。
从 OPlayer 的功能结构出发重做，砍掉了视频播放、图片浏览这些用不上的东西，
补上了原始版本没有的：多歌单、音轨提取、人声分离、降噪、在线链接解析。

- 包名：`com.dfy.rustplayer`
- 电脑版：Windows 10/11，单文件 `MusicBox.exe`（便携，免装 JRE）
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
- **定时停止**：播放详情页里可选 30 分钟 / 1 小时 / 2 小时 / 自定义时长，到点自动暂停
- 长按曲目可删除（本地文件真删；在线地址只从列表移除）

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

### 音频处理（手机端已停用）

> **2026-12-05 起手机端停用「去噪 / 只留人声 / 只留背景」三档，只保留「原样」。**
>
> 原因不是没做完，是硬件和模型的客观差距：真正能分开人声与伴奏的只有 AI 模型
> （UVR 的 MDX-Net）。这套权重原本是给电脑写的 —— 塞进手机要么量化成 INT8
> （实测输出误差 200%+，分离出来全是糊的），要么原权重硬跑（单个模型常驻内存
> 150 MB 以上，一首歌几分钟，中低端机直接被系统回收）。
>
> 这三个功能**在电脑版提供**，用的是同一批 UVR 官方模型。手机端界面上这三档
> 仍然显示，但置灰不可选，点一下会弹窗解释原因。

播放详情页的音效（系统 `AudioEffect.Equalizer` 5 段映射）不受影响，仍然可用。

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

## 电脑版（Windows）

同一个仓库里带 Windows 桌面版，功能和手机端逐项对齐，**只是把底部四个栏目搬到了左侧栏**：

| 手机端 | 电脑版 |
|---|---|
| 底部 曲库 / 在线 / 歌单 / 队列 | 左侧栏同名四项，加「工具」组（转换音轨、在线解析、存储位置） |
| 播放详情上拉面板 | 右侧信息栏，点曲目展开 |
| 系统 `AudioEffect` 均衡器 | 自己写的 10 段 EQ，作用在 PCM 上（不受声卡限制） |

电脑版能力：

- 曲库扫描（递归扫目录，读 ID3 标签）、六种排序、搜索
- 列表循环 / 单曲循环 / 随机播放，单击即播
- 视频转音频：MP3 / M4A / AAC / WAV / FLAC / OGG
- 音频处理五档：**原样 / 去噪 / 强力去噪 / 只留人声 / 只留背景**
  - 只留人声、只留背景走 **UVR 官方 MDX-Net 模型**（`Voc_FT` / `Inst_HQ_4`），
    在 ONNX Runtime 上跑，和 UVR5 GUI 里选同两个模型的效果一致
    （与 UVR 的 Python 参考实现比对：人声相关度 0.9987，伴奏 0.9448）
  - 去噪是自写谱减 + 三道门；**强力去噪**是给干净商业音乐准备的 ——
    没有安静段也强制处理，但只削 500 Hz 以下（风扇/空调/电流），高频细节不动
  - 干净素材选普通「去噪」会原样放过（设计如此），想看效果请选「强力去噪」
  - AI 模型是纯 CPU 推理，**不占显卡**；一首 4 分钟的歌约 1~3 分钟
- 在线链接解析（B站 / 快手 / 直链），可直接下载或送进转换器
- 自定义保存目录、自定义文件名、封面、可选删除源视频
- 定时停止、删除已解析文件
- 全部图标是 `Graphics2D` 自绘矢量图形，不依赖系统字体（避免中文/emoji 变方块）

播放实现是**一条常驻音频线 + ffmpeg 管道流式喂 PCM**，不落地临时 WAV。
早期版本用 `javax.sound.sampled.Clip` 反复 open/close，会有本地内存泄漏
（实测跑到 4 GB），已彻底换掉。

### 打包

```bat
cd pc
build_pc.bat      :: 编译 -> dist\MusicBoxPc.jar
make_exe.bat      :: jpackage 打成便携 exe\MusicBox\MusicBox.exe
```

`make_exe.bat` 会把 `jump3r`、`json.jar`、`dfycore.dll`、`ffmpeg.exe` / `ffprobe.exe`
一起塞进 `exe\MusicBox\`，整个目录拷走就能跑。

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
pc/                  Windows 桌面版（Swing 界面，复用同一份 Rust 核心）
  src/com/dfy/rustplayer/pc/PcApp.java        主界面与各页面
  src/com/dfy/rustplayer/pc/PcPlayer.java     常驻音频线 + ffmpeg 管道播放
  src/com/dfy/rustplayer/pc/PcConverter.java  视频转音频（调 ffmpeg）
  src/com/dfy/rustplayer/pc/PcStore.java      曲库扫描与歌单持久化
  src/com/dfy/rustplayer/pc/Icons.java        矢量图标
tools/               构建辅助 Python 脚本
models/README.md     模型下载说明
```

---

## 已知限制

1. **音效只有 5 段**。系统 `AudioEffect.Equalizer` 的频点和段数由机型硬件决定，
   代码只能把预设曲线映射过去。部分机型这 5 段甚至不生效 —— 要真正任意频点/Q 值，
   必须在 Rust 侧接管整条输出链路，工作量翻倍。
2. **MDX 分离慢，所以手机端停用**。一首 4 分钟的歌 PC 上约 1~3 分钟
   （一个 chunk 推理 2.8 s），手机 CPU 更慢且内存吃紧。试过 INT8 量化，
   实测输出误差 200%+，做不了 —— 这是手机端直接砍掉这三档的原因。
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

---

## 更新记录

### 2026-12-05

手机端
- 修：输出格式设置不生效（选了 M4A/WAV 仍然出 MP3）
- 修：WAV 输出「文件已损坏」—— 写 WAV 头时 `ByteBuffer` 默认大端，规范要求小端
- 修：转换出来的曲目在 App 内播不了 —— `content://` 被当成文件名传给 `setDataSource(String)`
- 修：删除时提示「这是个网址」—— 曲库存的是纯绝对路径，旧逻辑把「没有 scheme」误判成网址
- 新增：定时停止（30 分钟 / 1 小时 / 2 小时 / 自定义）
- 新增：长按删除已解析/已转换文件

电脑版
- 首个公开版本，功能与手机端逐项对齐，界面改为左侧栏 + 右侧内容
- 播放引擎重写为常驻音频线 + ffmpeg 管道，修掉 4 GB 内存泄漏与「播放速度飞快」
- 新增自定义存储位置、定时停止、删除

### 2026-12-05（第二次更新）

电脑版
- 换用 **UVR 官方 MDX-Net 模型**（`UVR-MDX-NET-Voc_FT` / `UVR-MDX-NET-Inst_HQ_4`）
  做「只留人声 / 只留背景」，替代原来的声道相干性启发式算法
  - 原算法对立体声混音的分离深度只有 3~5 dB，听感上等于没处理
  - 现在与 UVR 的 Python 参考实现比对：人声相关度 0.9987，伴奏 0.9448
  - ONNX Runtime 走 CPU，不需要显卡
- 新增「强力去噪」档：只削 500 Hz 以下，保住高频音乐细节
- 修：音效处理卡原来排在页面底部要滚动才看到，现在提到每页第一张卡
- 打包清理：`app/models/` 里不再混入测试脚本和 aar，`MusicBox.cfg` 去掉无效 classpath

手机端
- 停用「去噪 / 只留人声 / 只留背景」，只保留「原样」，界面上置灰并说明原因
- APK 体积 149 MB → **32.5 MB**（不再打包用不上的 125 MB 模型）

