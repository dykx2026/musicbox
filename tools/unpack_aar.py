# -*- coding: utf-8 -*-
"""解包 onnxruntime-android.aar 到目标目录（只需要 classes.jar + jni/*）。

AAR 就是个 zip：
  classes.jar           -> Java API
  jni/<abi>/*.so        -> 原生库
如果目标目录已经有 classes.jar 就跳过，重复构建不会反复解压。
"""
import os
import sys
import zipfile


def main():
    if len(sys.argv) < 3:
        print('usage: unpack_aar.py <aar> <dest>')
        return 2
    aar, dest = sys.argv[1], sys.argv[2]
    if not os.path.isfile(aar):
        print('missing: ' + aar)
        return 1
    os.makedirs(dest, exist_ok=True)
    with zipfile.ZipFile(aar) as z:
        for n in z.namelist():
            if n in ('classes.jar', 'R.txt', 'AndroidManifest.xml') or n.startswith('jni/'):
                z.extract(n, dest)
    print('unpacked -> ' + dest)
    return 0


if __name__ == '__main__':
    sys.exit(main())
