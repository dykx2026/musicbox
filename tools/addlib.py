# -*- coding: utf-8 -*-
"""
把 lib/<abi>/*.so 塞进 APK。

用法: python addlib.py <in.apk> <libdir> <out.apk>

- 已有条目原样复制（保持原来的压缩方式）
- .so 用 ZIP_STORED（不压缩）：Android 5.0+ 可以直接 mmap 未压缩的 so，
  压缩过的 so 会在安装时被解压到 data 分区，占双倍空间且加载更慢
- 后续 zipalign -p 4 负责把 so 对齐到 4KB 页边界（targetSdk 30+ 的硬要求，
  没对齐会在部分机型上装不上或加载失败）
"""
import os
import sys
import zipfile

SO_EXT = ('.so',)


def main():
    if len(sys.argv) != 4:
        print('用法: python addlib.py <in.apk> <libdir> <out.apk>')
        return 2

    src, libdir, dst = sys.argv[1], sys.argv[2], sys.argv[3]
    if not os.path.isdir(libdir):
        print('ADD_LIB_ERROR: 找不到目录 %s' % libdir)
        return 1

    # 收集所有 so
    entries = []
    for abi in sorted(os.listdir(libdir)):
        adir = os.path.join(libdir, abi)
        if not os.path.isdir(adir):
            continue
        for fn in sorted(os.listdir(adir)):
            if not fn.endswith(SO_EXT):
                continue
            full = os.path.join(adir, fn)
            arc = 'lib/%s/%s' % (abi, fn)
            entries.append((arc, full, os.path.getsize(full)))

    if not entries:
        print('ADD_LIB_ERROR: %s 下没有找到 .so' % libdir)
        return 1

    with zipfile.ZipFile(src, 'r') as zin:
        with zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED) as zout:
            for item in zin.infolist():
                data = zin.read(item.filename)
                # 保持原压缩方式；目录条目跳过
                if item.filename.endswith('/'):
                    continue
                zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
                zi.compress_type = item.compress_type
                zi.external_attr = item.external_attr
                zout.writestr(zi, data)

            for arc, full, size in entries:
                zi = zipfile.ZipInfo(arc, date_time=(2026, 1, 1, 0, 0, 0))
                zi.compress_type = zipfile.ZIP_STORED
                zi.external_attr = 0o644 << 16
                with open(full, 'rb') as f:
                    zout.writestr(zi, f.read())
                print('  + %-48s %8d bytes' % (arc, size))

    print('ADD_LIB_OK (%d 个 so)' % len(entries))
    return 0


if __name__ == '__main__':
    sys.exit(main())
