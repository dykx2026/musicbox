package com.dfy.rustplayer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 往 MP3 文件最前面写 ID3v2.3 头，只做一件事：塞一张封面（APIC 帧）。
 *
 * jump3r 只出纯 MP3 帧、不带任何标签，所以封面得自己拼。
 * ID3v2.3 的头是 10 字节，紧跟若干帧；APIC 帧的尺寸字段是普通的大端 32 位，
 * 只有最外面那个 header size 用 synchsafe（每字节只用低 7 位）。
 */
public final class Id3 {

    private Id3() {
    }

    /** 生成 ID3v2.3 头 + 一个 APIC 封面帧，直接写进输出流 */
    public static void writeHeader(OutputStream os, byte[] jpeg) throws IOException {
        if (jpeg == null || jpeg.length == 0) return;

        byte[] mime = "image/jpeg".getBytes(StandardCharsets.ISO_8859_1);

        // APIC 帧体：编码(1) + MIME\0 + 图片类型(1) + 描述\0 + 图片数据
        int bodyLen = 1 + mime.length + 1 + 1 + 1 + jpeg.length;
        ByteArrayOutputStream frame = new ByteArrayOutputStream(bodyLen + 10);

        frame.write('A');
        frame.write('P');
        frame.write('I');
        frame.write('C');
        frame.write((bodyLen >> 24) & 0xFF);
        frame.write((bodyLen >> 16) & 0xFF);
        frame.write((bodyLen >> 8) & 0xFF);
        frame.write(bodyLen & 0xFF);
        frame.write(0);           // flags hi
        frame.write(0);           // flags lo
        frame.write(0);           // text encoding: ISO-8859-1
        frame.write(mime);
        frame.write(0);           // MIME 结尾
        frame.write(3);           // picture type 3 = front cover
        frame.write(0);           // 描述字符串结尾（空描述）
        frame.write(jpeg);

        byte[] f = frame.toByteArray();
        int tagSize = f.length;   // 只有帧，没有额外 padding

        byte[] head = new byte[10];
        head[0] = 'I';
        head[1] = 'D';
        head[2] = '3';
        head[3] = 3;              // v2.3
        head[4] = 0;
        head[5] = 0;              // flags：不设 unsynchronisation
        head[6] = (byte) ((tagSize >> 21) & 0x7F);
        head[7] = (byte) ((tagSize >> 14) & 0x7F);
        head[8] = (byte) ((tagSize >> 7) & 0x7F);
        head[9] = (byte) (tagSize & 0x7F);

        os.write(head);
        os.write(f);
    }

    /** 把图片字节裁成合法 JPEG（有些图库给的是 PNG，这里只做透传前的简单判断） */
    public static boolean looksLikeJpeg(byte[] b) {
        return b != null && b.length > 3
                && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8;
    }
}
