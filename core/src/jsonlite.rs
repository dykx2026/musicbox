// 极简 JSON 读写：只要够解析播放列表和曲库即可
#[derive(Clone, Debug, PartialEq)]
pub enum JVal {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
    Arr(Vec<JVal>),
    Obj(Vec<(String, JVal)>),
}

impl JVal {
    pub fn get(&self, key: &str) -> Option<&JVal> {
        match self {
            JVal::Obj(m) => m.iter().find(|(k, _)| k == key).map(|(_, v)| v),
            _ => None,
        }
    }
    pub fn as_str(&self) -> Option<&str> {
        match self {
            JVal::Str(s) => Some(s.as_str()),
            _ => None,
        }
    }
    pub fn as_f64(&self) -> f64 {
        match self {
            JVal::Num(n) => *n,
            JVal::Str(s) => s.parse().unwrap_or(0.0),
            JVal::Bool(b) => {
                if *b {
                    1.0
                } else {
                    0.0
                }
            }
            _ => 0.0,
        }
    }
    pub fn as_i64(&self) -> i64 {
        self.as_f64() as i64
    }
    pub fn as_arr(&self) -> Option<&Vec<JVal>> {
        match self {
            JVal::Arr(a) => Some(a),
            _ => None,
        }
    }
}

pub fn escape(s: &str) -> String {
    let mut o = String::with_capacity(s.len() + 8);
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            '\r' => o.push_str("\\r"),
            '\t' => o.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                o.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => o.push(c),
        }
    }
    o
}

struct P<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> P<'a> {
    fn ws(&mut self) {
        while self.i < self.b.len() {
            match self.b[self.i] {
                b' ' | b'\t' | b'\n' | b'\r' => self.i += 1,
                _ => break,
            }
        }
    }
    fn peek(&self) -> u8 {
        if self.i < self.b.len() {
            self.b[self.i]
        } else {
            0
        }
    }
    fn val(&mut self) -> Option<JVal> {
        self.ws();
        match self.peek() {
            b'{' => self.obj(),
            b'[' => self.arr(),
            b'"' => self.text().map(JVal::Str),
            b't' => {
                if self.lit(b"true") {
                    Some(JVal::Bool(true))
                } else {
                    None
                }
            }
            b'f' => {
                if self.lit(b"false") {
                    Some(JVal::Bool(false))
                } else {
                    None
                }
            }
            b'n' => {
                if self.lit(b"null") {
                    Some(JVal::Null)
                } else {
                    None
                }
            }
            _ => self.num(),
        }
    }
    fn lit(&mut self, w: &[u8]) -> bool {
        if self.b.len() >= self.i + w.len() && &self.b[self.i..self.i + w.len()] == w {
            self.i += w.len();
            true
        } else {
            false
        }
    }
    fn num(&mut self) -> Option<JVal> {
        let st = self.i;
        if self.peek() == b'-' {
            self.i += 1;
        }
        while self.i < self.b.len() {
            match self.b[self.i] {
                b'0'..=b'9' | b'.' | b'e' | b'E' | b'+' | b'-' => self.i += 1,
                _ => break,
            }
        }
        let s = std::str::from_utf8(&self.b[st..self.i]).ok()?;
        s.parse::<f64>().ok().map(JVal::Num)
    }
    fn text(&mut self) -> Option<String> {
        if self.peek() != b'"' {
            return None;
        }
        self.i += 1;
        let mut o = String::new();
        let mut chunk = self.i;
        while self.i < self.b.len() {
            let c = self.b[self.i];
            if c == b'"' {
                o.push_str(std::str::from_utf8(&self.b[chunk..self.i]).ok()?);
                self.i += 1;
                return Some(o);
            }
            if c == b'\\' {
                o.push_str(std::str::from_utf8(&self.b[chunk..self.i]).ok()?);
                self.i += 1;
                let e = self.peek();
                self.i += 1;
                match e {
                    b'"' => o.push('"'),
                    b'\\' => o.push('\\'),
                    b'/' => o.push('/'),
                    b'b' => o.push('\u{8}'),
                    b'f' => o.push('\u{c}'),
                    b'n' => o.push('\n'),
                    b'r' => o.push('\r'),
                    b't' => o.push('\t'),
                    b'u' => {
                        let h = std::str::from_utf8(
                            self.b.get(self.i..self.i + 4).unwrap_or(b"0000"),
                        )
                        .unwrap_or("0000");
                        self.i += 4;
                        let cp = u32::from_str_radix(h, 16).unwrap_or(0);
                        if (0xD800..0xDC00).contains(&cp) {
                            // 代理对高段
                            if self.peek() == b'\\' && self.b.get(self.i + 1) == Some(&b'u') {
                                let h2 = std::str::from_utf8(
                                    self.b.get(self.i + 2..self.i + 6).unwrap_or(b"0000"),
                                )
                                .unwrap_or("0000");
                                let lo = u32::from_str_radix(h2, 16).unwrap_or(0);
                                if (0xDC00..0xE000).contains(&lo) {
                                    self.i += 6;
                                    let full = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                                    if let Some(ch) = char::from_u32(full) {
                                        o.push(ch);
                                    }
                                }
                            }
                        } else if let Some(ch) = char::from_u32(cp) {
                            o.push(ch);
                        }
                    }
                    _ => {}
                }
                chunk = self.i;
                continue;
            }
            self.i += 1;
        }
        None
    }
    fn arr(&mut self) -> Option<JVal> {
        self.i += 1;
        let mut v = Vec::new();
        loop {
            self.ws();
            if self.peek() == b']' {
                self.i += 1;
                return Some(JVal::Arr(v));
            }
            let x = self.val()?;
            v.push(x);
            self.ws();
            match self.peek() {
                b',' => self.i += 1,
                b']' => {
                    self.i += 1;
                    return Some(JVal::Arr(v));
                }
                _ => return None,
            }
        }
    }
    fn obj(&mut self) -> Option<JVal> {
        self.i += 1;
        let mut v = Vec::new();
        loop {
            self.ws();
            if self.peek() == b'}' {
                self.i += 1;
                return Some(JVal::Obj(v));
            }
            let k = self.text()?;
            self.ws();
            if self.peek() != b':' {
                return None;
            }
            self.i += 1;
            let x = self.val()?;
            v.push((k, x));
            self.ws();
            match self.peek() {
                b',' => self.i += 1,
                b'}' => {
                    self.i += 1;
                    return Some(JVal::Obj(v));
                }
                _ => return None,
            }
        }
    }
}

pub fn parse(s: &str) -> Option<JVal> {
    let mut p = P {
        b: s.as_bytes(),
        i: 0,
    };
    p.val()
}
