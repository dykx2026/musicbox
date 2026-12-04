// JNI 接口层（不依赖任何 crate：函数表由 tools/gen_jni_table.py 从 jni.h 生成）
pub mod fx;
mod jni_table;
mod jsonlite;
mod model;
mod state;
mod utf;

use jni_table::{table, JNIEnv, JNINativeInterface};
use model::{arr_to_json, parse_arr, Track};
use state::State;
use std::ffi::{c_char, c_void, CStr, CString};
use std::sync::Mutex;

type NewStringUTF = unsafe extern "C" fn(*const c_void, *const c_char) -> *mut c_void;
type GetStringUTFChars =
    unsafe extern "C" fn(*const c_void, *mut c_void, *mut u8) -> *const c_char;
type ReleaseStringUTFChars =
    unsafe extern "C" fn(*const c_void, *mut c_void, *const c_char);

static STATE: Mutex<Option<State>> = Mutex::new(None);

fn read_str(env: JNIEnv, s: *mut c_void) -> String {
    if s.is_null() || env.is_null() {
        return String::new();
    }
    unsafe {
        let t = table(env);
        let f: GetStringUTFChars = std::mem::transmute(t.GetStringUTFChars);
        let p = f(env.cast(), s, std::ptr::null_mut());
        if p.is_null() {
            return String::new();
        }
        let bytes = CStr::from_ptr(p).to_bytes();
        let out = utf::decode_mutf8(bytes);
        let r: ReleaseStringUTFChars = std::mem::transmute(t.ReleaseStringUTFChars);
        r(env.cast(), s, p);
        out
    }
}

fn new_str(env: JNIEnv, s: &str) -> *mut c_void {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    unsafe {
        let t = table(env);
        let f: NewStringUTF = std::mem::transmute(t.NewStringUTF);
        let mut v = utf::encode_mutf8(s);
        v.retain(|b| *b != 0);
        match CString::new(v) {
            Ok(cs) => f(env.cast(), cs.as_ptr()),
            Err(_) => std::ptr::null_mut(),
        }
    }
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> Option<R> {
    match STATE.lock() {
        Ok(mut g) => {
            if g.is_none() {
                *g = Some(State::new(""));
            }
            g.as_mut().map(f)
        }
        Err(_) => None,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_ping(_env: JNIEnv, _c: *mut c_void) -> i32 {
    42
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_version(
    env: JNIEnv,
    _c: *mut c_void,
) -> *mut c_void {
    new_str(env, "rust-core 1.0.0")
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_init(
    env: JNIEnv,
    _c: *mut c_void,
    dir: *mut c_void,
) {
    let d = read_str(env, dir);
    if let Ok(mut g) = STATE.lock() {
        *g = Some(State::new(&d));
    }
}

// ---------------- 播放列表 ----------------

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_addTracks(
    env: JNIEnv,
    _c: *mut c_void,
    json: *mut c_void,
) -> *mut c_void {
    let text = read_str(env, json);
    let items = parse_arr(&text);
    let r = with(|s| {
        let added = s.add_tracks(&items);
        format!(
            "{{\"ok\":1,\"added\":{},\"size\":{}}}",
            added,
            s.playlist.len()
        )
    })
    .unwrap_or_else(|| "{\"ok\":0}".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_insertTracks(
    env: JNIEnv,
    _c: *mut c_void,
    at: i32,
    json: *mut c_void,
) -> *mut c_void {
    let text = read_str(env, json);
    let items = parse_arr(&text);
    let r = with(|s| {
        let added = s.insert_tracks(at, &items);
        format!(
            "{{\"ok\":1,\"added\":{},\"size\":{}}}",
            added,
            s.playlist.len()
        )
    })
    .unwrap_or_else(|| "{\"ok\":0}".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_removeAt(
    env: JNIEnv,
    _c: *mut c_void,
    idx: i32,
) -> *mut c_void {
    let ok = with(|s| s.remove_at(idx)).unwrap_or(false);
    new_str(env, &format!("{{\"ok\":{}}}", if ok { 1 } else { 0 }))
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_moveTrack(
    env: JNIEnv,
    _c: *mut c_void,
    from: i32,
    to: i32,
) -> *mut c_void {
    let ok = with(|s| s.move_track(from, to)).unwrap_or(false);
    new_str(env, &format!("{{\"ok\":{}}}", if ok { 1 } else { 0 }))
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_clearPlaylist(
    env: JNIEnv,
    _c: *mut c_void,
) -> *mut c_void {
    with(|s| s.clear_playlist());
    new_str(env, "{\"ok\":1,\"size\":0}")
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_playlist(
    env: JNIEnv,
    _c: *mut c_void,
) -> *mut c_void {
    let r = with(|s| arr_to_json(&s.playlist)).unwrap_or_else(|| "[]".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_playlistSize(
    _env: JNIEnv,
    _c: *mut c_void,
) -> i32 {
    with(|s| s.playlist.len() as i32).unwrap_or(0)
}

// ---------------- 曲库 ----------------

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_setLibrary(
    env: JNIEnv,
    _c: *mut c_void,
    json: *mut c_void,
) -> i32 {
    let text = read_str(env, json);
    let items = parse_arr(&text);
    with(|s| {
        s.set_library(items);
        s.library.len() as i32
    })
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_library(
    env: JNIEnv,
    _c: *mut c_void,
) -> *mut c_void {
    let r = with(|s| arr_to_json(&s.library)).unwrap_or_else(|| "[]".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_searchLibrary(
    env: JNIEnv,
    _c: *mut c_void,
    q: *mut c_void,
) -> *mut c_void {
    let text = read_str(env, q);
    let r = with(|s| arr_to_json(&s.search_library(&text))).unwrap_or_else(|| "[]".to_string());
    new_str(env, &r)
}

// ---------------- 队列 ----------------

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_setShuffle(
    _env: JNIEnv,
    _c: *mut c_void,
    on: u8,
    cur: i32,
) {
    with(|s| s.set_shuffle(on != 0, cur));
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_setRepeat(
    _env: JNIEnv,
    _c: *mut c_void,
    mode: i32,
) {
    with(|s| s.set_repeat(mode));
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_nextIndex(
    _env: JNIEnv,
    _c: *mut c_void,
    cur: i32,
    auto: u8,
) -> i32 {
    with(|s| s.next_index(cur, auto != 0)).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_prevIndex(
    _env: JNIEnv,
    _c: *mut c_void,
    cur: i32,
) -> i32 {
    with(|s| s.prev_index(cur)).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_rebuildOrder(
    _env: JNIEnv,
    _c: *mut c_void,
    cur: i32,
) {
    with(|s| s.rebuild_order(cur));
}

// ---------------- 工具 ----------------

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_outputPath(
    env: JNIEnv,
    _c: *mut c_void,
    base: *mut c_void,
    title: *mut c_void,
) -> *mut c_void {
    let b = read_str(env, base);
    let t = read_str(env, title);
    let r = with(|s| s.output_path(&b, &t)).unwrap_or_else(|| format!("{}/{}.mp3", b, t));
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_escape(
    env: JNIEnv,
    _c: *mut c_void,
    s: *mut c_void,
) -> *mut c_void {
    let v = read_str(env, s);
    new_str(env, &jsonlite::escape(&v))
}

/// Java 侧组装一条 Track 的 JSON，避免在 Java 里手写转义
#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_makeTrack(
    env: JNIEnv,
    _c: *mut c_void,
    id: i32,
    title: *mut c_void,
    artist: *mut c_void,
    album: *mut c_void,
    path: *mut c_void,
    dur: i32,
) -> *mut c_void {
    let t = Track {
        id: id as i64,
        title: read_str(env, title),
        artist: read_str(env, artist),
        album: read_str(env, album),
        path: read_str(env, path),
        dur: dur as i64,
    };
    new_str(env, &t.to_json())
}

// ---------------- 歌单 ----------------

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_listsJson(
    env: JNIEnv,
    _c: *mut c_void,
) -> *mut c_void {
    let r = with(|s| s.lists_brief_json()).unwrap_or_else(|| "[]".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_createList(
    env: JNIEnv,
    _c: *mut c_void,
    name: *mut c_void,
) -> i64 {
    let n = read_str(env, name);
    with(|s| s.create_list(&n)).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_renameList(
    env: JNIEnv,
    _c: *mut c_void,
    id: i64,
    name: *mut c_void,
) -> i32 {
    let n = read_str(env, name);
    let ok = with(|s| s.rename_list(id, &n)).unwrap_or(false);
    if ok {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_deleteList(
    _env: JNIEnv,
    _c: *mut c_void,
    id: i64,
) -> i32 {
    let ok = with(|s| s.delete_list(id)).unwrap_or(false);
    if ok {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_addToList(
    env: JNIEnv,
    _c: *mut c_void,
    id: i64,
    json: *mut c_void,
) -> *mut c_void {
    let text = read_str(env, json);
    let items = parse_arr(&text);
    let r = with(|s| {
        let (added, size) = s.add_to_list(id, &items);
        format!("{{\"ok\":1,\"added\":{},\"size\":{}}}", added, size)
    })
    .unwrap_or_else(|| "{\"ok\":0}".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_removeFromList(
    _env: JNIEnv,
    _c: *mut c_void,
    id: i64,
    idx: i32,
) -> i32 {
    let ok = with(|s| s.remove_from_list(id, idx)).unwrap_or(false);
    if ok {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_listTracks(
    env: JNIEnv,
    _c: *mut c_void,
    id: i64,
) -> *mut c_void {
    let r = with(|s| s.list_tracks_json(id)).unwrap_or_else(|| "[]".to_string());
    new_str(env, &r)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_loadList(
    _env: JNIEnv,
    _c: *mut c_void,
    id: i64,
    replace: u8,
) -> i32 {
    with(|s| s.load_list(id, replace != 0) as i32).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_saveQueueToList(
    _env: JNIEnv,
    _c: *mut c_void,
    id: i64,
) -> i32 {
    with(|s| s.save_queue_to_list(id) as i32).unwrap_or(0)
}

// ================================================================ 音频效果
//
// Java 侧传 float[] 进来，Rust 处理完再 new 一个 float[] 回去。
// 句柄放全局表里，避免把裸指针交给 JVM 侧的 long（容易被误用）。

type GetArrayLength = unsafe extern "C" fn(*const c_void, *mut c_void) -> i32;
type GetFloatArrayElements =
    unsafe extern "C" fn(*const c_void, *mut c_void, *mut u8) -> *mut f32;
type ReleaseFloatArrayElements =
    unsafe extern "C" fn(*const c_void, *mut c_void, *mut f32, i32);
type NewFloatArray = unsafe extern "C" fn(*const c_void, i32) -> *mut c_void;
type SetFloatArrayRegion =
    unsafe extern "C" fn(*const c_void, *mut c_void, i32, i32, *const f32);

const JNI_ABORT: i32 = 2;

fn read_f32(env: JNIEnv, arr: *mut c_void) -> Vec<f32> {
    if arr.is_null() || env.is_null() {
        return Vec::new();
    }
    unsafe {
        let t = table(env);
        let get_len: GetArrayLength = std::mem::transmute(t.GetArrayLength);
        let n = get_len(env.cast(), arr);
        if n <= 0 {
            return Vec::new();
        }
        let get: GetFloatArrayElements = std::mem::transmute(t.GetFloatArrayElements);
        let p = get(env.cast(), arr, std::ptr::null_mut());
        if p.is_null() {
            return Vec::new();
        }
        let out = std::slice::from_raw_parts(p, n as usize).to_vec();
        let rel: ReleaseFloatArrayElements = std::mem::transmute(t.ReleaseFloatArrayElements);
        rel(env.cast(), arr, p, JNI_ABORT);
        out
    }
}

fn new_f32(env: JNIEnv, data: &[f32]) -> *mut c_void {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    unsafe {
        let t = table(env);
        let new_arr: NewFloatArray = std::mem::transmute(t.NewFloatArray);
        let arr = new_arr(env.cast(), data.len() as i32);
        if arr.is_null() || data.is_empty() {
            return arr;
        }
        let set: SetFloatArrayRegion = std::mem::transmute(t.SetFloatArrayRegion);
        set(env.cast(), arr, 0, data.len() as i32, data.as_ptr());
        arr
    }
}

use std::collections::HashMap;

static FX_REGS: Mutex<Option<HashMap<i64, fx::Fx>>> = Mutex::new(None);
static FX_SEQ: std::sync::atomic::AtomicI64 = std::sync::atomic::AtomicI64::new(1);

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_fxCreate(
    _env: JNIEnv,
    _c: *mut c_void,
    mode: i32,
    ch: i32,
    rate: i32,
) -> i64 {
    let h = FX_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    if let Ok(mut g) = FX_REGS.lock() {
        if g.is_none() {
            *g = Some(HashMap::new());
        }
        if let Some(m) = g.as_mut() {
            let chs = if ch >= 2 { 2 } else { 1 };
            m.insert(h, fx::Fx::new(mode, chs, rate));
        }
    }
    h
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_fxProcess(
    env: JNIEnv,
    _c: *mut c_void,
    handle: i64,
    buf: *mut c_void,
) -> *mut c_void {
    let input = read_f32(env, buf);
    if input.is_empty() {
        return new_f32(env, &[]);
    }
    let mut out: Vec<f32> = Vec::new();
    if let Ok(mut g) = FX_REGS.lock() {
        if let Some(m) = g.as_mut() {
            if let Some(f) = m.get_mut(&(handle as i64)) {
                let ch = f.channels();
                let frames = input.len() / ch;
                out = f.process(&input, frames);
            }
        }
    }
    new_f32(env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_fxFlush(
    env: JNIEnv,
    _c: *mut c_void,
    handle: i64,
) -> *mut c_void {
    let mut out: Vec<f32> = Vec::new();
    if let Ok(mut g) = FX_REGS.lock() {
        if let Some(m) = g.as_mut() {
            if let Some(f) = m.get_mut(&(handle as i64)) {
                out = f.flush();
            }
        }
    }
    new_f32(env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_dfy_rustplayer_Core_fxFree(
    _env: JNIEnv,
    _c: *mut c_void,
    handle: i64,
) {
    if let Ok(mut g) = FX_REGS.lock() {
        if let Some(m) = g.as_mut() {
            m.remove(&(handle as i64));
        }
    }
}
