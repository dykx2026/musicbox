# 第三方组件与许可（Third-Party Notices）

本项目主体以 **MIT** 协议发布（见 `LICENSE`）。但它链接、打包或运行时依赖了若干第三方组件，
这些组件**不受 MIT 约束，各自遵循自己的许可**。下面逐项列出，包括许可类型、用途、
以及分发时你可能需要履行的义务。

如果你要把本项目（或修改版）分发给别人，请把这份文件一起带上。

---

## 1. ONNX Runtime —— MIT

| 项 | 内容 |
|---|---|
| 项目 | ONNX Runtime（`microsoft/onnxruntime`） |
| 版本 | 1.19.2（Android AAR，未修改） |
| 许可 | MIT License |
| 用途 | 在设备上推理 MDX-Net 人声分离模型 |
| 分发形式 | `libonnxruntime.so` + `libonnxruntime4j_jni.so` + `classes.jar`，均**原样**打包进 APK |
| 获取 | https://github.com/microsoft/onnxruntime/releases （`onnxruntime-android-1.19.2.aar`） |

MIT 只要求保留版权声明与许可正文，无源码开放义务。

---

## 2. jump3r（LAME 的 Java 移植）—— LGPL-2.1

| 项 | 内容 |
|---|---|
| 项目 | jump3r（Ken Händel 等，LAME 3.98.4 的纯 Java 移植） |
| 版本 | 1.0.5 |
| 许可 | **GNU Lesser General Public License v2.1**（LGPL-2.1） |
| 用途 | MP3 编码（本项目唯一的 MP3 编码器） |
| 分发形式 | `jump3r-1.0.5.jar`，**未做任何修改**，作为独立 jar 直接参与 dex 打包 |
| 源码获取 | https://sourceforge.net/projects/jump3r/ |

### ⚠️ 分发时请注意

LGPL-2.1 与 MIT 不同，它有**额外义务**。本项目采取的处理方式是：

1. **不修改** jump3r 的任何代码或资源；
2. 它作为**可独立替换的 jar** 参与构建（见 `local.properties` 的 `LAMEJAR`，
   构建时同名替换即可），不与本项目代码合并、不内联；
3. 提供源码获取途径（上方链接）。

如果你要**商业分发**，或者对 jump3r 做了修改，请自行确认是否需要：
- 附上 LGPL-2.1 全文；
- 提供修改后的 jump3r 源码；
- 保证用户可以用自己的版本替换这个库。

**只想自用、不想操心许可**：把「输出格式」里的 MP3 换掉即可 —— 本项目还支持
M4A / AAC / WAV 输出，这三条路径完全不经过 jump3r（用的是系统 MediaCodec 与自写封装），
此时可以把 jump3r 从构建中彻底移除。

---

## 3. MDX-Net 模型权重 —— MIT

| 项 | 内容 |
|---|---|
| 模型 | `UVR-MDX-NET-Voc_FT.onnx`（人声）、`UVR-MDX-NET-Inst_HQ_4.onnx`（伴奏） |
| 来源 | Ultimate Vocal Remover 官方模型集（`Anjok07/ultimatevocalremovergui`，MIT） |
| 网络结构 | MDX-Net（`kuielab/mdx-net`，MIT） |
| 用途 | 「只留人声」「只留背景」两档 |
| 分发形式 | 作为 APK 的 assets **原样**打包，未做量化或再训练 |

- UVR 项目许可：https://github.com/Anjok07/ultimatevocalremovergui/blob/master/LICENSE
- MDX-Net 论文与代码：https://github.com/kuielab/mdx-net

两处上游都是 MIT。但**模型权重本身的商用授权**由发布方（UVR / kuielab）决定，
上游并未逐文件给出独立许可声明。个人使用没有争议；**商业用途请自行向模型发布方确认**。

模型文件不进 git 仓库（单个 59~66 MB），通过 Release 附件分发，见 `models/README.md`。

---

## 4. org.json —— JSON.org License（"shall be used for Good, not Evil"）

| 项 | 内容 |
|---|---|
| 项目 | JSON-java（`stleary/JSON-java`） |
| 用途 | **仅电脑端单元测试**用（`hosttest/lib/json.jar`） |
| 是否进 APK | **否**。APK 里用的是 Android 自带的 `org.json` |
| 许可 | JSON.org 许可：可自由用于善，不可用于恶（原文如此） |

只在测试里用，不影响 App 分发。

---

## 5. Rust 依赖

`core/Cargo.toml` 里 **`[dependencies]` 是空的** —— Rust 核心零第三方 crate 依赖，
这也是为什么 APK 里没有别的 `.so`。

`hosttest`（电脑端测试工程）同样没有第三方依赖。

历史说明：本项目曾引入 `nnnoiseless`（RNNoise 的纯 Rust 实现）做「去噪」档，
已于 2026-12-04 移除 —— 实测它对音乐是净损失（乐句收尾处造出 0.63 幅度爆音、
低频整体 -7.6 dB、电平抖动 3.5 dB）。现「去噪」档是自写的谱减 + 三道门算法，
不依赖任何模型或第三方代码。

---

## 6. 本项目自身代码

`core/src/*.rs`、`app/java/com/dfy/rustplayer/*.java`、`tools/*.py`、
各 `*.bat` —— 均为原创，遵循根目录 `LICENSE`（MIT）。

其中 `app/java/javax/sound/sampled/AudioFormat.java` 是一个**极简 stub**
（仅为让 javac 在 Android 平台上编译通 jump3r 而存在），不属于任何第三方项目。

---

## 关于「混合协议」的一点说明

有人会问：MIT 项目里放 LGPL 的库，合规吗？答案是**可以**，但要满足 LGPL 的附加条件
（主要是"可替换性"与"源码可得"），本项目的处理方式见第 2 节。这是业界常见做法
（例如很多播放器都用 LGPL 的解码器）。

但如果你希望**整包只有一个协议**、省掉全部法务顾虑，最干净的做法是：
移除 jump3r（去掉 MP3 输出），项目就只剩 MIT 组件了 —— M4A / AAC / WAV 完全够用。
