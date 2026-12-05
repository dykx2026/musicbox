// JNI 用的是「modified UTF-8」(CESU-8)：BMP 外字符（emoji 等）会被拆成代理对编码。
// 这里做双向转换，避免歌名里的 emoji 变乱码。

pub fn decode_mutf8(b: &[u8]) -> String {
    let mut out: Vec<u16> = Vec::with_capacity(b.len());
    let mut i = 0usize;
    while i < b.len() {
        let c = b[i];
        if c < 0x80 {
            out.push(c as u16);
            i += 1;
        } else if c & 0xE0 == 0xC0 {
            if i + 1 >= b.len() {
                break;
            }
            let cp = (((c & 0x1F) as u16) << 6) | ((b[i + 1] & 0x3F) as u16);
            out.push(cp);
            i += 2;
        } else if c & 0xF0 == 0xE0 {
            if i + 2 >= b.len() {
                break;
            }
            let cp = (((c & 0x0F) as u16) << 12)
                | (((b[i + 1] & 0x3F) as u16) << 6)
                | ((b[i + 2] & 0x3F) as u16);
            out.push(cp);
            i += 3;
        } else if c & 0xF8 == 0xF0 {
            // 标准 4 字节 UTF-8（个别实现会这样输出）
            if i + 3 >= b.len() {
                break;
            }
            let cp = (((c & 0x07) as u32) << 18)
                | (((b[i + 1] & 0x3F) as u32) << 12)
                | (((b[i + 2] & 0x3F) as u32) << 6)
                | ((b[i + 3] & 0x3F) as u32);
            if let Some(ch) = char::from_u32(cp) {
                let mut buf = [0u16; 2];
                for u in ch.encode_utf16(&mut buf) {
                    out.push(*u);
                }
            }
            i += 4;
        } else {
            i += 1;
        }
    }
    String::from_utf16_lossy(&out)
}

pub fn encode_mutf8(s: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(s.len() + 8);
    for ch in s.chars() {
        let cp = ch as u32;
        if cp == 0 {
            out.extend_from_slice(&[0xC0, 0x80]);
        } else if cp < 0x80 {
            out.push(cp as u8);
        } else if cp < 0x800 {
            out.push(0xC0 | (cp >> 6) as u8);
            out.push(0x80 | (cp & 0x3F) as u8);
        } else if cp < 0x10000 {
            out.push(0xE0 | (cp >> 12) as u8);
            out.push(0x80 | ((cp >> 6) & 0x3F) as u8);
            out.push(0x80 | (cp & 0x3F) as u8);
        } else {
            // 拆成代理对
            let v = cp - 0x10000;
            let hi = 0xD800 + ((v >> 10) as u32);
            let lo = 0xDC00 + ((v & 0x3FF) as u32);
            for u in [hi, lo] {
                out.push(0xE0 | (u >> 12) as u8);
                out.push(0x80 | ((u >> 6) & 0x3F) as u8);
                out.push(0x80 | (u & 0x3F) as u8);
            }
        }
    }
    out
}
