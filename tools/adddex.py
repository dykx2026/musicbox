# -*- coding: utf-8 -*-
"""往 apk 里塞 classes.dex。
关键：resources.arsc 必须 STORED（不压缩），否则 targetSdk>=30 会被拒装。
其余条目保持原压缩方式。
"""
import sys
import zipfile

apk_in, dex_path, apk_out = sys.argv[1], sys.argv[2], sys.argv[3]

MUST_STORE = {"resources.arsc"}

with zipfile.ZipFile(apk_in, "r") as zin, \
     zipfile.ZipFile(apk_out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zout:
    for item in zin.infolist():
        if item.filename in ("classes.dex",):
            continue
        data = zin.read(item.filename)
        zi = zipfile.ZipInfo(item.filename, date_time=(2026, 1, 1, 0, 0, 0))
        if item.filename in MUST_STORE or item.filename.endswith(".so"):
            zi.compress_type = zipfile.ZIP_STORED
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
        zi.external_attr = item.external_attr
        zout.writestr(zi, data)
    with open(dex_path, "rb") as f:
        dex = f.read()
    zi = zipfile.ZipInfo("classes.dex", date_time=(2026, 1, 1, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_DEFLATED
    zout.writestr(zi, dex)

print("dex 已嵌入：%d 字节 -> %s" % (len(dex), apk_out))
