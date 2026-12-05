// 电脑端逻辑测试：直接跑在这些纯逻辑模块上，不需要手机。
// 跑法：cd D:\Apps\_apkbuild\rustplayer\hosttest && cargo test --target x86_64-pc-windows-gnu

use coretest::model::Track;
use coretest::state::{sanitize, State};
use std::fs;
use std::path::PathBuf;

fn tmpdir(tag: &str) -> String {
    let mut p = std::env::temp_dir();
    p.push(format!("dfy_coretest_{}_{}", tag, std::process::id()));
    let _ = fs::remove_dir_all(&p);
    fs::create_dir_all(&p).ok();
    p.to_string_lossy().to_string()
}

fn t(id: i64, title: &str) -> Track {
    Track {
        id,
        title: title.to_string(),
        artist: "测试歌手".to_string(),
        album: "测试专辑".to_string(),
        path: format!("/sdcard/Music/{}.mp3", title),
        dur: 180,
    }
}

fn nt(path: &str) -> Track {
    Track {
        id: 0,
        title: "在线".to_string(),
        artist: "网络".to_string(),
        album: String::new(),
        path: path.to_string(),
        dur: 200,
    }
}

// ---------------------------------------------------------------- 核心：不覆盖

/// 这是用户报的 OPlayer bug：往播放列表加新歌会把前面的顶掉。
#[test]
fn add_tracks_appends_and_never_overwrites() {
    let d = tmpdir("append");
    let mut s = State::new(&d);

    assert_eq!(s.add_tracks(&[t(1, "A")]), 1);
    assert_eq!(s.playlist.len(), 1);

    assert_eq!(s.add_tracks(&[t(2, "B")]), 1);
    assert_eq!(s.playlist.len(), 2, "第二首不能把第一首顶掉");

    assert_eq!(s.add_tracks(&[t(3, "C")]), 1);
    assert_eq!(s.playlist.len(), 3);

    // 一次性加一批
    assert_eq!(s.add_tracks(&[t(4, "D"), t(5, "E")]), 2);
    assert_eq!(s.playlist.len(), 5);

    let titles: Vec<&str> = s.playlist.iter().map(|x| x.title.as_str()).collect();
    assert_eq!(titles, vec!["A", "B", "C", "D", "E"], "顺序必须保持加入顺序");
    fs::remove_dir_all(&d).ok();
}

#[test]
fn add_tracks_dedups_by_key() {
    let d = tmpdir("dedup");
    let mut s = State::new(&d);
    s.add_tracks(&[t(1, "A")]);
    assert_eq!(s.add_tracks(&[t(1, "A")]), 0, "同一 id 不该重复加");
    assert_eq!(s.playlist.len(), 1);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn online_track_dedup_by_path() {
    let d = tmpdir("onlinededup");
    let mut s = State::new(&d);
    s.add_tracks(&[nt("https://x/a.m4a")]);
    assert_eq!(s.add_tracks(&[nt("https://x/a.m4a")]), 0);
    assert_eq!(s.add_tracks(&[nt("https://x/b.m4a")]), 1);
    assert_eq!(s.playlist.len(), 2);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn insert_tracks_at_position() {
    let d = tmpdir("insert");
    let mut s = State::new(&d);
    s.add_tracks(&[t(1, "A"), t(2, "C")]);
    assert_eq!(s.insert_tracks(1, &[t(3, "B")]), 1);
    let titles: Vec<&str> = s.playlist.iter().map(|x| x.title.as_str()).collect();
    assert_eq!(titles, vec!["A", "B", "C"]);
    // 越界位置夹到末尾
    assert_eq!(s.insert_tracks(99, &[t(4, "D")]), 1);
    assert_eq!(s.playlist.last().unwrap().title, "D");
    fs::remove_dir_all(&d).ok();
}

#[test]
fn remove_and_move() {
    let d = tmpdir("rmmv");
    let mut s = State::new(&d);
    s.add_tracks(&[t(1, "A"), t(2, "B"), t(3, "C")]);
    assert!(s.remove_at(1));
    assert_eq!(s.playlist.len(), 2);
    assert!(!s.remove_at(9), "越界删除应返回 false");
    assert!(s.move_track(0, 1));
    let titles: Vec<&str> = s.playlist.iter().map(|x| x.title.as_str()).collect();
    assert_eq!(titles, vec!["C", "A"]);
    assert!(!s.move_track(0, 0), "原地移动应返回 false");
    fs::remove_dir_all(&d).ok();
}

// ---------------------------------------------------------------- 歌单

#[test]
fn songlist_create_and_accumulate() {
    let d = tmpdir("list");
    let mut s = State::new(&d);

    let id1 = s.create_list("我的歌单");
    let id2 = s.create_list("另一个");
    assert_ne!(id1, id2, "歌单 id 不能重复");

    let (added, size) = s.add_to_list(id1, &[t(1, "A"), t(2, "B")]);
    assert_eq!((added, size), (2, 2));

    // 再加，不能覆盖前面的
    let (added, size) = s.add_to_list(id1, &[t(3, "C")]);
    assert_eq!((added, size), (1, 3), "加歌单必须累加，不能覆盖");

    // 去重
    let (added, size) = s.add_to_list(id1, &[t(1, "A")]);
    assert_eq!((added, size), (0, 3));

    // 另一个歌单互不影响
    let (added, size) = s.add_to_list(id2, &[t(9, "Z")]);
    assert_eq!((added, size), (1, 1));

    fs::remove_dir_all(&d).ok();
}

#[test]
fn songlist_persists_across_restart() {
    let d = tmpdir("listpersist");
    {
        let mut s = State::new(&d);
        let id = s.create_list("跨重启");
        s.add_to_list(id, &[t(1, "A"), t(2, "B")]);
    }
    let s2 = State::new(&d);
    assert_eq!(s2.lists.len(), 1);
    assert_eq!(s2.lists[0].name, "跨重启");
    assert_eq!(s2.lists[0].tracks.len(), 2);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn songlist_rename_delete() {
    let d = tmpdir("listrd");
    let mut s = State::new(&d);
    let id = s.create_list("旧名");
    assert!(s.rename_list(id, "新名"));
    assert_eq!(s.lists[0].name, "新名");
    assert!(!s.rename_list(id, "   "), "空名不该改成功");
    assert!(s.delete_list(id));
    assert!(!s.delete_list(id), "删两次第二次应 false");
    assert!(s.lists.is_empty());
    fs::remove_dir_all(&d).ok();
}

#[test]
fn load_list_replace_vs_append() {
    let d = tmpdir("loadlist");
    let mut s = State::new(&d);
    let id = s.create_list("L");
    s.add_to_list(id, &[t(1, "A"), t(2, "B")]);
    s.add_tracks(&[t(7, "已有")]);

    // 追加模式：原有歌还在
    s.load_list(id, false);
    assert_eq!(s.playlist.len(), 3);

    // 替换模式：队列严格等于歌单
    s.load_list(id, true);
    let titles: Vec<&str> = s.playlist.iter().map(|x| x.title.as_str()).collect();
    assert_eq!(titles, vec!["A", "B"]);

    // 不存在的歌单
    assert_eq!(s.load_list(9999, true), 0);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn save_queue_to_list() {
    let d = tmpdir("saveq");
    let mut s = State::new(&d);
    let id = s.create_list("存队列");
    s.add_tracks(&[t(1, "A"), t(2, "B")]);
    assert_eq!(s.save_queue_to_list(id), 2);
    assert_eq!(s.lists[0].tracks.len(), 2);
    // 再存一次不重复加
    assert_eq!(s.save_queue_to_list(id), 2);
    assert_eq!(s.lists[0].tracks.len(), 2);
    fs::remove_dir_all(&d).ok();
}

// ---------------------------------------------------------------- 队列持久化

#[test]
fn playlist_survives_restart() {
    let d = tmpdir("plpersist");
    {
        let mut s = State::new(&d);
        s.add_tracks(&[t(1, "A"), t(2, "B")]);
        s.set_repeat(2);
    }
    let s2 = State::new(&d);
    assert_eq!(s2.playlist.len(), 2);
    assert_eq!(s2.repeat, 2);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn playlist_file_is_valid_json_after_reload() {
    let d = tmpdir("jsonok");
    {
        let mut s = State::new(&d);
        s.add_tracks(&[t(1, "带\"引号\"的歌"), t(2, "反斜杠\\测试")]);
    }
    let raw = fs::read_to_string(PathBuf::from(&d).join("playlist.json")).unwrap();
    let s2 = State::new(&d);
    assert_eq!(s2.playlist.len(), 2, "特殊字符不能把 JSON 写坏");
    assert!(raw.contains("引号"));
    fs::remove_dir_all(&d).ok();
}

// ---------------------------------------------------------------- 下一首 / 上一首

#[test]
fn next_index_modes() {
    let d = tmpdir("next");
    let mut s = State::new(&d);
    s.add_tracks(&[t(1, "A"), t(2, "B"), t(3, "C")]);

    s.set_repeat(0);
    assert_eq!(s.next_index(0, false), 1);
    assert_eq!(s.next_index(2, true), -1, "不循环时自动到底应返回 -1");
    assert_eq!(s.next_index(2, false), 0, "手动点下一首应回到第一首");

    s.set_repeat(1);
    assert_eq!(s.next_index(2, true), 0, "列表循环");

    s.set_repeat(2);
    assert_eq!(s.next_index(1, true), 1, "单曲循环返回自己");
    assert_eq!(s.next_index(1, false), 2, "单曲循环手动下一首要往前走");

    fs::remove_dir_all(&d).ok();
}

#[test]
fn next_index_empty_and_prev() {
    let d = tmpdir("empty");
    let s = State::new(&d);
    assert_eq!(s.next_index(0, true), -1);
    assert_eq!(s.prev_index(0), -1);

    let mut s2 = State::new(&d);
    s2.add_tracks(&[t(1, "A"), t(2, "B")]);
    assert_eq!(s2.prev_index(0), 1, "第一首往前应绕到最后一首");
    assert_eq!(s2.prev_index(1), 0);
    fs::remove_dir_all(&d).ok();
}

#[test]
fn shuffle_order_covers_all() {
    let d = tmpdir("shuffle");
    let mut s = State::new(&d);
    let items: Vec<Track> = (1..=20).map(|i| t(i, &format!("S{}", i))).collect();
    s.add_tracks(&items);
    s.set_shuffle(true, 0);
    let mut o = s.order.clone();
    assert_eq!(o.len(), 20);
    o.sort();
    o.dedup();
    assert_eq!(o.len(), 20, "随机顺序必须是 0..n 的排列");
    assert_eq!(s.order[0], 0, "当前曲目应被放到队首");
    fs::remove_dir_all(&d).ok();
}

// ---------------------------------------------------------------- 搜索

#[test]
fn search_library_matches_fields() {
    let d = tmpdir("search");
    let mut s = State::new(&d);
    s.set_library(vec![
        t(1, "晴天"),
        Track {
            id: 2,
            title: "Lemon".into(),
            artist: "米津玄師".into(),
            album: "STRAY SHEEP".into(),
            path: "/x/2.mp3".into(),
            dur: 1,
        },
    ]);
    assert_eq!(s.search_library("晴").len(), 1);
    assert_eq!(s.search_library("米津").len(), 1, "应能按歌手搜");
    assert_eq!(s.search_library("stray").len(), 1, "应忽略大小写");
    assert_eq!(s.search_library("").len(), 2, "空串返回全部");
    assert_eq!(s.search_library("不存在").len(), 0);
    fs::remove_dir_all(&d).ok();
}

// ---------------------------------------------------------------- 文件名处理

#[test]
fn sanitize_removes_illegal_chars() {
    assert_eq!(sanitize("a/b\\c:d*e?f\"g<h>i|j"), "a_b_c_d_e_f_g_h_i_j");
    assert_eq!(sanitize("正常中文 123"), "正常中文 123");
    assert_eq!(sanitize("换\n行\t符"), "换_行_符");
}

#[test]
fn output_path_avoids_overwrite() {
    let d = tmpdir("outpath");
    let mut s = State::new(&d);
    let p1 = s.output_path(&d, "晴天");
    assert!(p1.ends_with("晴天.mp3"));
    fs::write(&p1, b"x").unwrap();
    let p2 = s.output_path(&d, "晴天");
    assert!(p2.ends_with("晴天(1).mp3"), "重名要自动编号，不能覆盖已有文件");
    // 空标题兜底
    let p3 = s.output_path(&d, "   ");
    assert!(p3.ends_with("未命名.mp3"));
    fs::remove_dir_all(&d).ok();
}
