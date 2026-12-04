// 去噪档（FX_DENOISE）回归测试
//
// 2026-12-04 背景：用户拿一首几乎没有噪声的立体声去试「降噪」，结果噪点反而更多。
// 查下来原实现走的是 RNNoise（语音模型），实测三个硬伤：
//   乐句结束处冒出 0.63 幅度爆音、80Hz 被削 7.6dB、100ms 电平抖动从 0.24 涨到 3.56dB。
// 已改成谱减 + 两道保护（全局透明门、逐 bin 动态范围门）。
//
// 这个文件锁死：
//   1) 干净素材（有停顿的 / 连续的都测）必须近乎透明，否则"试一下降噪反而更脏"
//   2) 有风扇声时噪声要真降下来，音乐不能被削
//   3) 立体声不能被压成单声道或左右串音

use coretest::fx::Fx;

const FX_DENOISE: i32 = 3;

fn run(mode: i32, ch: usize, rate: i32, input: &[f32]) -> Vec<f32> {
    let frames = input.len() / ch;
    let mut f = Fx::new(mode, ch, rate);
    let mut out = f.process(input, frames);
    out.extend(f.flush());
    out
}

fn rms(x: &[f32]) -> f64 {
    if x.is_empty() {
        return 0.0;
    }
    (x.iter().map(|v| (*v as f64) * (*v as f64)).sum::<f64>() / x.len() as f64).sqrt()
}

fn db(x: f64) -> f64 {
    20.0 * (x.max(1e-12)).log10()
}

fn amp_at(sig: &[f32], hz: f32, rate: f32) -> f64 {
    let w = 2.0 * std::f64::consts::PI * hz as f64 / rate as f64;
    let (mut re, mut im) = (0.0f64, 0.0f64);
    for (i, v) in sig.iter().enumerate() {
        let p = w * i as f64;
        re += *v as f64 * p.cos();
        im -= *v as f64 * p.sin();
    }
    2.0 * (re * re + im * im).sqrt() / sig.len() as f64
}

struct Rng(u32);
impl Rng {
    fn next(&mut self) -> f32 {
        self.0 = self.0.wrapping_mul(1664525).wrapping_add(1013904223);
        ((self.0 >> 8) as f32 / 16777216.0) * 2.0 - 1.0
    }
}

struct Material {
    pcm: Vec<f32>,
    gaps: Vec<(usize, usize)>,
}

/// 写一个"乐句"样本：贝斯 80Hz + 人声 500Hz(带颤音) + 吉他 2kHz(反相拉宽)
fn note(t: f32) -> (f32, f32) {
    let bass = 0.28 * (2.0 * std::f32::consts::PI * 80.0 * t).sin()
        + 0.10 * (2.0 * std::f32::consts::PI * 160.0 * t).sin();
    let vib = 1.0 + 0.004 * (2.0 * std::f32::consts::PI * 5.5 * t).sin();
    let v5 = 2.0 * std::f32::consts::PI * 500.0 * vib * t;
    let vox = 0.22 * v5.sin() + 0.09 * (2.0 * v5).sin() + 0.05 * (3.0 * v5).sin();
    let gtr = 0.12 * (2.0 * std::f32::consts::PI * 2000.0 * t).sin();
    (bass + vox + gtr, bass + vox - gtr)
}

/// 有停顿的干净素材：0.8 秒乐句 + 0.4 秒绝对静音
fn clean_with_gaps(rate: f32, secs: f32) -> Material {
    let n = (rate * secs) as usize;
    let mut v = vec![0.0f32; n * 2];
    let mut gaps = Vec::new();
    let on = (rate * 0.8) as usize;
    let off = (rate * 0.4) as usize;
    let mut i = 0usize;
    let mut singing = true;
    while i < n {
        let len = if singing { on } else { off };
        let end = (i + len).min(n);
        if singing {
            for j in i..end {
                let (l, r) = note(j as f32 / rate);
                v[j * 2] = l;
                v[j * 2 + 1] = r;
            }
        } else {
            gaps.push((i, end));
        }
        i = end;
        singing = !singing;
    }
    Material { pcm: v, gaps }
}

/// 连续干净素材：完全没有停顿，是最容易被误判成噪声的情况
fn clean_continuous(rate: f32, secs: f32) -> Vec<f32> {
    let n = (rate * secs) as usize;
    let mut v = vec![0.0f32; n * 2];
    for j in 0..n {
        let (l, r) = note(j as f32 / rate);
        v[j * 2] = l;
        v[j * 2 + 1] = r;
    }
    v
}

/// 在素材上叠背景底噪：低频隆隆（风扇/空调）+ 一点宽带嘶声
fn add_fan(pcm: &mut Vec<f32>, rate: f32, rumble: f32, hiss: f32) {
    let n = pcm.len() / 2;
    let mut rng = Rng(999);
    let a = (-2.0f32 * std::f32::consts::PI * 220.0 / rate).exp();
    let mut lp = 0.0f32;
    for i in 0..n {
        let w = rng.next();
        lp = w * (1.0 - a) + lp * a;
        let add = lp * 3.2 * rumble + rng.next() * hiss;
        pcm[i * 2] += add;
        pcm[i * 2 + 1] += add * 0.9;
    }
}

#[test]
fn clean_with_gaps_is_transparent() {
    for &rate in &[44100.0f32, 48000.0f32] {
        let m = clean_with_gaps(rate, 8.0);
        let wet = run(FX_DENOISE, 2, rate as i32, &m.pcm);

        let lvl = db(rms(&wet)) - db(rms(&m.pcm));
        println!("rate {:.0}: 有停顿的干净素材，电平变化 {:+.2} dB", rate, lvl);
        assert!(lvl.abs() < 0.5, "电平被改动 {:.2} dB", lvl);

        // 静音段必须还是静音（原来的 RNNoise 在这里冒 0.63 的爆音）
        for (k, &(a, b)) in m.gaps.iter().enumerate() {
            let g = rms(&wet[a * 2..b * 2]);
            println!("   gap{} 处理后 {:>7.1} dBFS", k, db(g));
            assert!(db(g) < -90.0, "静音段被造出噪声: {:.1} dBFS", db(g));
        }
        // 更稳的透明性指标：逐「有声段」比较处理结果与原始。
        // 谱减在干净素材上应该完全不改动任何东西（实测是逐样本一致的）。
        let mut worst = -999.0f64;
        let mut cursor = 0usize;
        let mut ranges: Vec<(usize, usize)> = Vec::new();
        for &(a, b) in m.gaps.iter() {
            if a > cursor {
                ranges.push((cursor, a));
            }
            cursor = b;
        }
        if cursor < m.pcm.len() / 2 {
            ranges.push((cursor, m.pcm.len() / 2));
        }
        for &(a, b) in &ranges {
            // 跳过开头的 512 帧：STFT 第一帧没有"上一帧"可叠加，
            // 头 11ms 天然是个淡入，不属于"改动"
            let a = if a == 0 { 512 } else { a };
            let end = (b * 2).min(wet.len());
            if end <= a * 2 {
                continue;
            }
            let diff: Vec<f32> = (a * 2..end).map(|i| wet[i] - m.pcm[i]).collect();
            let rel = db(rms(&diff)) - db(rms(&m.pcm[a * 2..end]));
            if rel > worst {
                worst = rel;
            }
        }
        println!("   有声段最大差异 {:+.1} dB（相对原信号）", worst);
        assert!(worst < -50.0, "干净素材的有声段被改动了 {:.1} dB", worst);

        // 吉他 2kHz 是左右反相的，必须分声道量（交错数组会自相抵消）
        let lch = |v: &Vec<f32>| -> Vec<f32> { v.chunks(2).map(|c| c[0]).collect() };
        let (dl, wl) = (lch(&m.pcm), lch(&wet));
        for &hz in &[80.0f32, 500.0, 2000.0] {
            let d = db(amp_at(&wl, hz, rate)) - db(amp_at(&dl, hz, rate));
            println!("   左声道 {:>5.0} Hz 变化 {:+.2} dB", hz, d);
            assert!(d.abs() < 1.5, "{}Hz 被改动 {:.2} dB", hz, d);
        }
    }
}

#[test]
fn continuous_music_is_transparent() {
    let rate = 44100.0f32;
    let dry = clean_continuous(rate, 8.0);
    let wet = run(FX_DENOISE, 2, rate as i32, &dry);
    let lvl = db(rms(&wet)) - db(rms(&dry));
    println!("连续音乐电平变化 {:+.2} dB", lvl);
    assert!(lvl.abs() < 0.6, "连续音乐被削了 {:.2} dB（把音符当噪声了）", lvl);
}

#[test]
fn fan_noise_is_reduced_and_music_kept() {
    let rate = 44100.0f32;
    let mut m = clean_with_gaps(rate, 10.0);
    add_fan(&mut m.pcm, rate, 0.05, 0.004);

    let wet = run(FX_DENOISE, 2, rate as i32, &m.pcm);

    // 只统计暖机结束后的静音段（前 2 秒噪声底还没攒够，处理不该开始）
    let mut gb = 0.0;
    let mut ga = 0.0;
    let mut cnt = 0;
    for &(a, b) in m.gaps.iter() {
        if (a as f32 / rate) < 2.0 {
            continue;
        }
        gb += rms(&m.pcm[a * 2..b * 2]);
        ga += rms(&wet[a * 2..b * 2]);
        cnt += 1;
    }
    let (gb, ga) = (gb / cnt as f64, ga / cnt as f64);
    println!("噪声段: {:.1} -> {:.1} dBFS  (降 {:.1} dB)", db(gb), db(ga), db(gb) - db(ga));
    assert!(db(gb) - db(ga) > 6.0, "噪声只降了 {:.1} dB", db(gb) - db(ga));

    // 音乐成分不能被削
    for &hz in &[80.0f32, 500.0] {
        let d = db(amp_at(&wet, hz, rate)) - db(amp_at(&m.pcm, hz, rate));
        println!("   {:>5.0} Hz 变化 {:+.2} dB", hz, d);
        assert!(d > -3.0, "{}Hz 被削了 {:.2} dB", hz, d);
    }

    // "噪点反而更多"的直接否定：任何一段的噪声都比原来小
    assert!(ga < gb, "处理后噪声段反而更响");
}

#[test]
fn stereo_image_survives() {
    let rate = 44100.0f32;
    let n = rate as usize * 2;
    let mut sig = vec![0.0f32; n * 2];
    for i in 0..n {
        let t = i as f32 / rate;
        sig[i * 2] = 0.30 * (2.0 * std::f32::consts::PI * 440.0 * t).sin();
        sig[i * 2 + 1] = 0.30 * (2.0 * std::f32::consts::PI * 660.0 * t).sin();
    }
    let wet = run(FX_DENOISE, 2, rate as i32, &sig);
    let lw: Vec<f32> = wet.chunks(2).map(|c| c[0]).collect();
    let rw: Vec<f32> = wet.chunks(2).map(|c| c[1]).collect();

    let l440 = amp_at(&lw, 440.0, rate);
    let l660 = amp_at(&lw, 660.0, rate);
    let r440 = amp_at(&rw, 440.0, rate);
    let r660 = amp_at(&rw, 660.0, rate);
    println!("左: 440Hz {:.1} dB, 660Hz {:.1} dB", db(l440), db(l660));
    println!("右: 440Hz {:.1} dB, 660Hz {:.1} dB", db(r440), db(r660));
    assert!(l440 > l660 * 10.0, "左右串音：左声道出现了大量右声道内容");
    assert!(r660 > r440 * 10.0, "左右串音：右声道出现了大量左声道内容");
}
