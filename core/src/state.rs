// 播放列表 / 曲库 / 歌单 / 播放队列状态机 + 本地持久化
use crate::jsonlite::{escape, parse, JVal};
use crate::model::{arr_to_json, parse_arr, Track};
use std::fs;
use std::path::{Path, PathBuf};

/// 一个歌单 = 一个命名的曲目集合（和"当前播放队列"分开存）
pub struct SongList {
    pub id: i64,
    pub name: String,
    pub tracks: Vec<Track>,
}

impl SongList {
    pub fn to_json(&self) -> String {
        format!(
            "{{\"id\":{},\"name\":\"{}\",\"count\":{},\"tracks\":{}}}",
            self.id,
            escape(&self.name),
            self.tracks.len(),
            arr_to_json(&self.tracks)
        )
    }

    /// 列表页只要摘要，不带曲目
    pub fn to_brief(&self) -> String {
        format!(
            "{{\"id\":{},\"name\":\"{}\",\"count\":{}}}",
            self.id,
            escape(&self.name),
            self.tracks.len()
        )
    }
}

pub struct State {
    pub dir: PathBuf,
    pub playlist: Vec<Track>,
    pub library: Vec<Track>,
    pub lists: Vec<SongList>,
    pub next_list: i64,
    pub shuffle: bool,
    pub repeat: i32, // 0=不循环 1=列表循环 2=单曲循环
    pub order: Vec<usize>,
    pub rng: u64,
}

impl State {
    pub fn new(dir: &str) -> State {
        let mut s = State {
            dir: PathBuf::from(dir),
            playlist: Vec::new(),
            library: Vec::new(),
            lists: Vec::new(),
            next_list: 1,
            shuffle: false,
            repeat: 1,
            order: Vec::new(),
            rng: seed(),
        };
        s.load();
        s
    }

    fn pl_file(&self) -> PathBuf {
        self.dir.join("playlist.json")
    }
    fn lib_file(&self) -> PathBuf {
        self.dir.join("library.json")
    }
    fn cfg_file(&self) -> PathBuf {
        self.dir.join("settings.json")
    }
    fn lists_file(&self) -> PathBuf {
        self.dir.join("songlists.json")
    }

    pub fn load(&mut self) {
        let _ = fs::create_dir_all(&self.dir);
        if let Ok(t) = fs::read_to_string(self.pl_file()) {
            self.playlist = parse_arr(&t);
        }
        if let Ok(t) = fs::read_to_string(self.lib_file()) {
            self.library = parse_arr(&t);
        }
        if let Ok(t) = fs::read_to_string(self.cfg_file()) {
            if let Some(v) = parse(&t) {
                self.shuffle = matches!(v.get("shuffle"), Some(JVal::Bool(true)));
                self.repeat = v.get("repeat").map(|x| x.as_i64()).unwrap_or(1) as i32;
            }
        }
        self.load_lists();
        self.rebuild_order(-1);
    }

    fn load_lists(&mut self) {
        let Ok(t) = fs::read_to_string(self.lists_file()) else {
            return;
        };
        let Some(JVal::Arr(items)) = parse(&t) else {
            return;
        };
        for it in items {
            let id = it.get("id").map(|x| x.as_i64()).unwrap_or(0);
            let name = it
                .get("name")
                .and_then(|x| x.as_str())
                .unwrap_or("歌单")
                .to_string();
            let tracks = match it.get("tracks") {
                Some(JVal::Arr(a)) => a.iter().filter_map(Track::from_val).collect(),
                _ => Vec::new(),
            };
            self.lists.push(SongList { id, name, tracks });
            if id >= self.next_list {
                self.next_list = id + 1;
            }
        }
    }

    pub fn save_playlist(&self) {
        let _ = fs::create_dir_all(&self.dir);
        let tmp = self.dir.join("playlist.json.tmp");
        let _ = fs::write(&tmp, arr_to_json(&self.playlist));
        let _ = fs::rename(&tmp, self.pl_file());
    }

    pub fn save_library(&self) {
        let _ = fs::create_dir_all(&self.dir);
        let tmp = self.dir.join("library.json.tmp");
        let _ = fs::write(&tmp, arr_to_json(&self.library));
        let _ = fs::rename(&tmp, self.lib_file());
    }

    pub fn save_cfg(&self) {
        let _ = fs::create_dir_all(&self.dir);
        let t = format!(
            "{{\"shuffle\":{},\"repeat\":{}}}",
            self.shuffle, self.repeat
        );
        let _ = fs::write(self.cfg_file(), t);
    }

    pub fn save_lists(&self) {
        let _ = fs::create_dir_all(&self.dir);
        let mut s = String::from("[");
        for (i, l) in self.lists.iter().enumerate() {
            if i > 0 {
                s.push(',');
            }
            s.push_str(&l.to_json());
        }
        s.push(']');
        let tmp = self.dir.join("songlists.json.tmp");
        let _ = fs::write(&tmp, s);
        let _ = fs::rename(&tmp, self.lists_file());
    }

    // ---------- 播放列表（当前队列） ----------
    /// 追加曲目，按 key 去重；返回真正新增的条数。
    /// 关键点：只 push，绝不清空既有列表 —— 这是 OPlayer 覆盖 bug 的正解。
    pub fn add_tracks(&mut self, items: &[Track]) -> usize {
        let mut added = 0usize;
        for t in items {
            let k = t.key();
            if self.playlist.iter().any(|x| x.key() == k) {
                continue;
            }
            self.playlist.push(t.clone());
            added += 1;
        }
        if added > 0 {
            self.rebuild_order(-1);
            self.save_playlist();
        }
        added
    }

    /// 插入到指定位置（拖放/插入播放用），同样带去重
    pub fn insert_tracks(&mut self, at: i32, items: &[Track]) -> usize {
        let mut pos = if at < 0 {
            self.playlist.len()
        } else {
            (at as usize).min(self.playlist.len())
        };
        let mut added = 0usize;
        for t in items {
            let k = t.key();
            if self.playlist.iter().any(|x| x.key() == k) {
                continue;
            }
            self.playlist.insert(pos, t.clone());
            pos += 1;
            added += 1;
        }
        if added > 0 {
            self.rebuild_order(-1);
            self.save_playlist();
        }
        added
    }

    pub fn remove_at(&mut self, idx: i32) -> bool {
        if idx < 0 || idx as usize >= self.playlist.len() {
            return false;
        }
        self.playlist.remove(idx as usize);
        self.rebuild_order(-1);
        self.save_playlist();
        true
    }

    pub fn move_track(&mut self, from: i32, to: i32) -> bool {
        let n = self.playlist.len() as i32;
        if from < 0 || to < 0 || from >= n || to >= n || from == to {
            return false;
        }
        let t = self.playlist.remove(from as usize);
        self.playlist.insert(to as usize, t);
        self.rebuild_order(-1);
        self.save_playlist();
        true
    }

    pub fn clear_playlist(&mut self) {
        self.playlist.clear();
        self.order.clear();
        self.save_playlist();
    }

    // ---------- 歌单 ----------
    pub fn lists_brief_json(&self) -> String {
        let mut s = String::from("[");
        for (i, l) in self.lists.iter().enumerate() {
            if i > 0 {
                s.push(',');
            }
            s.push_str(&l.to_brief());
        }
        s.push(']');
        s
    }

    pub fn create_list(&mut self, name: &str) -> i64 {
        let id = self.next_list;
        self.next_list += 1;
        let nm = if name.trim().is_empty() {
            format!("歌单 {}", id)
        } else {
            name.trim().to_string()
        };
        self.lists.push(SongList {
            id,
            name: nm,
            tracks: Vec::new(),
        });
        self.save_lists();
        id
    }

    pub fn rename_list(&mut self, id: i64, name: &str) -> bool {
        let nm = name.trim().to_string();
        if nm.is_empty() {
            return false;
        }
        match self.lists.iter_mut().find(|l| l.id == id) {
            Some(l) => {
                l.name = nm;
                self.save_lists();
                true
            }
            None => false,
        }
    }

    pub fn delete_list(&mut self, id: i64) -> bool {
        let n = self.lists.len();
        self.lists.retain(|l| l.id != id);
        let ok = self.lists.len() != n;
        if ok {
            self.save_lists();
        }
        ok
    }

    /// 往歌单里加曲目（同样是累加去重，不覆盖）
    pub fn add_to_list(&mut self, id: i64, items: &[Track]) -> (usize, usize) {
        let Some(l) = self.lists.iter_mut().find(|l| l.id == id) else {
            return (0, 0);
        };
        let mut added = 0usize;
        for t in items {
            let k = t.key();
            if l.tracks.iter().any(|x| x.key() == k) {
                continue;
            }
            l.tracks.push(t.clone());
            added += 1;
        }
        let size = l.tracks.len();
        if added > 0 {
            self.save_lists();
        }
        (added, size)
    }

    pub fn remove_from_list(&mut self, id: i64, idx: i32) -> bool {
        let Some(l) = self.lists.iter_mut().find(|l| l.id == id) else {
            return false;
        };
        if idx < 0 || idx as usize >= l.tracks.len() {
            return false;
        }
        l.tracks.remove(idx as usize);
        self.save_lists();
        true
    }

    pub fn list_tracks_json(&self, id: i64) -> String {
        match self.lists.iter().find(|l| l.id == id) {
            Some(l) => arr_to_json(&l.tracks),
            None => "[]".to_string(),
        }
    }

    /// 把歌单内容载入当前播放队列。replace=true 表示替换队列。
    /// 两种模式都去重，replace 模式下队列和歌单严格一致。
    pub fn load_list(&mut self, id: i64, replace: bool) -> usize {
        let Some(l) = self.lists.iter().find(|l| l.id == id) else {
            return 0;
        };
        let items = l.tracks.clone();
        if replace {
            self.playlist = items;
            self.rebuild_order(-1);
            self.save_playlist();
            self.playlist.len()
        } else {
            self.add_tracks(&items);
            self.playlist.len()
        }
    }

    /// 把当前队列整体存进歌单（累加去重）
    pub fn save_queue_to_list(&mut self, id: i64) -> usize {
        let items = self.playlist.clone();
        let (_, size) = self.add_to_list(id, &items);
        size
    }

    // ---------- 曲库 ----------
    pub fn set_library(&mut self, items: Vec<Track>) {
        self.library = items;
        self.save_library();
    }

    pub fn search_library(&self, q: &str) -> Vec<Track> {
        let ql = q.to_lowercase();
        if ql.is_empty() {
            return self.library.clone();
        }
        self.library
            .iter()
            .filter(|t| {
                t.title.to_lowercase().contains(&ql)
                    || t.artist.to_lowercase().contains(&ql)
                    || t.album.to_lowercase().contains(&ql)
            })
            .cloned()
            .collect()
    }

    // ---------- 队列 ----------
    fn rand(&mut self) -> usize {
        // xorshift64*
        let mut x = self.rng;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.rng = x;
        (x.wrapping_mul(0x2545F4914F6CDD1D) >> 33) as usize
    }

    /// 重建随机播放顺序，cur 放到队首
    pub fn rebuild_order(&mut self, cur: i32) {
        let n = self.playlist.len();
        self.order = (0..n).collect();
        // 先打乱
        for i in (1..n).rev() {
            let j = self.rand() % (i + 1);
            self.order.swap(i, j);
        }
        if cur >= 0 && (cur as usize) < n {
            if let Some(p) = self.order.iter().position(|&x| x as i32 == cur) {
                self.order.swap(0, p);
            }
        }
    }

    pub fn set_shuffle(&mut self, on: bool, cur: i32) {
        self.shuffle = on;
        if on {
            self.rebuild_order(cur);
        }
        self.save_cfg();
    }

    pub fn set_repeat(&mut self, mode: i32) {
        self.repeat = mode.clamp(0, 2);
        self.save_cfg();
    }

    /// 下一首。auto=true 表示"播完自动切"，此时单曲循环应返回自身、不循环到底返回 -1。
    pub fn next_index(&self, cur: i32, auto: bool) -> i32 {
        let n = self.playlist.len() as i32;
        if n == 0 {
            return -1;
        }
        if auto && self.repeat == 2 {
            return cur;
        }
        if self.shuffle && self.order.len() as i32 == n {
            let pos = self
                .order
                .iter()
                .position(|&x| x as i32 == cur)
                .unwrap_or(0);
            let nxt = pos as i32 + 1;
            if nxt < self.order.len() as i32 {
                return self.order[nxt as usize] as i32;
            }
            if self.repeat == 1 || !auto {
                return self.order[0] as i32;
            }
            return -1;
        }
        let nxt = cur + 1;
        if nxt < n {
            return nxt;
        }
        if self.repeat == 1 || !auto {
            return 0;
        }
        -1
    }

    pub fn prev_index(&self, cur: i32) -> i32 {
        let n = self.playlist.len() as i32;
        if n == 0 {
            return -1;
        }
        if self.shuffle && self.order.len() as i32 == n {
            let pos = self
                .order
                .iter()
                .position(|&x| x as i32 == cur)
                .unwrap_or(0);
            if pos > 0 {
                return self.order[pos - 1] as i32;
            }
            return self.order[self.order.len() - 1] as i32;
        }
        if cur - 1 >= 0 {
            cur - 1
        } else {
            n - 1
        }
    }

    /// 生成不重名的输出路径：<base>/<标题>.mp3
    pub fn output_path(&self, base: &str, title: &str) -> String {
        let mut name = sanitize(if title.trim().is_empty() {
            "未命名"
        } else {
            title
        });
        if name.chars().count() > 60 {
            name = name.chars().take(60).collect();
        }
        let dir = Path::new(base);
        let mut p = dir.join(format!("{}.mp3", name));
        let mut i = 1;
        while p.exists() {
            p = dir.join(format!("{}({}).mp3", name, i));
            i += 1;
            if i > 999 {
                break;
            }
        }
        p.to_string_lossy().to_string()
    }
}

pub fn sanitize(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | '\n' | '\r' | '\t' => {
                o.push('_')
            }
            c => o.push(c),
        }
    }
    let t = o.trim().trim_matches('.').to_string();
    if t.is_empty() {
        "未命名".to_string()
    } else {
        t
    }
}

fn seed() -> u64 {
    use std::time::{SystemTime, UNIX_EPOCH};
    let n = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0x9E3779B97F4A7C15);
    if n == 0 {
        0x9E3779B97F4A7C15
    } else {
        n
    }
}
