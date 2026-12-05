# 模型与运行时依赖

这些文件**不进 git 仓库**（单个体积 59~66 MB，且是二进制权重），需要自己放进来。
放好之后 `app/assets/mdx/` 和 `deps/` 下的对应位置就能构建了。

---

## 1. MDX-Net 人声分离模型（必需，缺了构建会产不出 APK）

下载后放进 **`app/assets/mdx/`**：

| 文件名 | 大小 | SHA-256 | 用途 |
|---|---|---|---|
| `UVR-MDX-NET-Voc_FT.onnx` | 66,762,490 B | `534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111` | 只留人声 |
| `UVR-MDX-NET-Inst_HQ_4.onnx` | 59,074,342 B | `3c4b5b9b05090fdf238f38ba5046813982d50e2a652e9cb3324ea79720c3c9c8` | 只留背景 |

**来源**：Ultimate Vocal Remover 官方模型集（UVR，MIT）
<https://github.com/Anjok07/ultimatevocalremovergui>

也可从本仓库的 Release 页直接下载（附件名同文件名）。

**关于许可**：UVR 项目与 MDX-Net 网络结构（`kuielab/mdx-net`）都是 MIT；
模型权重本身的商用授权请自行向发布方确认。个人使用无争议。

**放错位置的症状**：APK 能构建成功但很小（约 24 MB），「只留人声 / 只留背景」
一点就报"模型加载失败"。

---

## 2. ONNX Runtime Android（必需）

放到 **`deps/onnxruntime-android.aar`**：

<https://github.com/microsoft/onnxruntime/releases>

版本 1.19.2（`onnxruntime-android-1.19.2.aar`，约 27 MB，MIT）。
构建脚本会自动把它解包到 `.cache/ort/`，取 `classes.jar` 和 `jni/<abi>/*.so`。

> 换别的 1.x 版本一般也能用，只要 AAR 里有 `classes.jar` 和
> `jni/arm64-v8a/libonnxruntime.so`。

---

## 3. jump3r（MP3 编码器，必需 —— 除非你砍掉 MP3 输出）

放到 **`deps/jump3r-1.0.5.jar`**（约 353 KB，**LGPL-2.1**，见 `THIRD_PARTY_NOTICES.md`）：

<https://sourceforge.net/projects/jump3r/files/jump3r/1.0.5/>

> 不要 MP3 输出的话，把 `build_apk.bat` 里 `%LAMEJAR%` 从 javac/d8 的参数里去掉，
> 并删掉 `Converter.java` 里走 MP3 的那条分支即可。M4A / AAC / WAV 不依赖它。

---

## 4. 其它（只影响构建，不影响源码阅读）

| 需要什么 | 放哪 | 说明 |
|---|---|---|
| JDK 17 | `local.properties` 的 `JDK` | javac / keytool |
| Android build-tools（aapt2 / d8 / zipalign / apksigner） | `BT` | 本机用的是 34.0.x |
| `android.jar`（platform 34） | `ANDROID_JAR` | 编译用 |
| Android NDK r26d | `NDK` | 交叉编译 Rust 核心 |
| MinGW-w64（w64devkit 即可） | `MINGW_BIN` | 仅 Windows 上做 host 测试需要 |
| 签名密钥库 | `KS` + `KS_PASS` / `KEY_PASS` / `KEY_ALIAS` | 自己生成一个就行，见 README |

`deps/` 与 `app/assets/mdx/` 都在 `.gitignore` 里，不会被误提交。
