// 曲目模型
use crate::jsonlite::{escape, JVal};

#[derive(Clone, Debug, Default)]
pub struct Track {
    pub id: i64,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub path: String,
    pub dur: i64,
}

impl Track {
    pub fn to_json(&self) -> String {
        format!(
            "{{\"id\":{},\"title\":\"{}\",\"artist\":\"{}\",\"album\":\"{}\",\"path\":\"{}\",\"dur\":{}}}",
            self.id,
            escape(&self.title),
            escape(&self.artist),
            escape(&self.album),
            escape(&self.path),
            self.dur
        )
    }

    pub fn from_val(v: &JVal) -> Option<Track> {
        let path = v.get("path").and_then(|x| x.as_str()).unwrap_or("").to_string();
        if path.is_empty() {
            return None;
        }
        Some(Track {
            id: v.get("id").map(|x| x.as_i64()).unwrap_or(0),
            title: v
                .get("title")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string(),
            artist: v
                .get("artist")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string(),
            album: v
                .get("album")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string(),
            path,
            dur: v.get("dur").map(|x| x.as_i64()).unwrap_or(0),
        })
    }

    /// 唯一键：有 MediaStore id 用 id，没有就用路径
    pub fn key(&self) -> String {
        if self.id != 0 {
            format!("i{}", self.id)
        } else {
            format!("p{}", self.path)
        }
    }

    pub fn display(&self) -> String {
        let a = if self.artist.is_empty() {
            "未知歌手"
        } else {
            self.artist.as_str()
        };
        format!("{} - {}", self.title, a)
    }
}

pub fn arr_to_json(list: &[Track]) -> String {
    let mut s = String::from("[");
    for (i, t) in list.iter().enumerate() {
        if i > 0 {
            s.push(',');
        }
        s.push_str(&t.to_json());
    }
    s.push(']');
    s
}

pub fn parse_arr(text: &str) -> Vec<Track> {
    match crate::jsonlite::parse(text) {
        Some(JVal::Arr(a)) => a.iter().filter_map(Track::from_val).collect(),
        _ => Vec::new(),
    }
}
