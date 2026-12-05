# 从 NDK 的 jni.h 解析 JNINativeInterface 字段顺序，生成 Rust 函数表结构体。
# JNI 函数的第一个参数是 JNINativeInterface**（指向函数表的指针），
# 与 jni-sys 的定义一致：JNIEnv = *const *const JNINativeInterface
import re, sys, io

SRC = r"D:\Apps\_apkbuild\android-ndk-r26d\toolchains\llvm\prebuilt\windows-x86_64\sysroot\usr\include\jni.h"
OUT = r"D:\Apps\_apkbuild\rustplayer\core\src\jni_table.rs"

text = io.open(SRC, "r", encoding="utf-8", errors="replace").read()
start = text.index("struct JNINativeInterface {")
end = text.index("};", start)
body = text[start:end]

fields = []
for m in re.finditer(r"^\s*void\s*\*\s*(\w+)\s*;", body, re.M):
    fields.append((m.start(), m.group(1)))
for m in re.finditer(r"\(\s*\*\s*(\w+)\s*\)\s*\(", body):
    fields.append((m.start(), m.group(1)))
fields.sort()
names = [n for _, n in fields]

print("found", len(names), "fields")
if len(names) < 200:
    print("too few, abort")
    sys.exit(1)

lines = ["// 由 tools/gen_jni_table.py 从 NDK jni.h 自动生成，勿手改",
         "#![allow(non_snake_case, dead_code)]",
         "",
         "use std::ffi::c_void;",
         "",
         "#[repr(C)]",
         "pub struct JNINativeInterface {"]
for n in names:
    lines.append("    pub %s: *mut c_void," % n)
lines += ["}",
          "",
          "pub type JNIEnv = *const *const JNINativeInterface;",
          "",
          "/// 取函数表（JNIEnv 解一层）",
          "#[inline]",
          "pub unsafe fn table(env: JNIEnv) -> &'static JNINativeInterface {",
          "    &**env",
          "}",
          ""]

io.open(OUT, "w", encoding="utf-8").write("\n".join(lines))
print("wrote", OUT)
for k in ["GetVersion", "NewStringUTF", "GetStringUTFChars", "ReleaseStringUTFChars"]:
    print(k, "index", names.index(k) if k in names else "MISSING")
