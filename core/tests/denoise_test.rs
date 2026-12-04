// 「去噪」档（FX_DENOISE）的行为契约
//
// 2026-12-04 大改：原来是 RNNoise（语音模型），实测在音乐上是净损失——
//   乐句结束处冒出 0.63 幅度爆音、80Hz 整体 -7.6dB、连续音乐被当噪声削掉 10dB。
// 现在改成谱减 + 两道门：
//   ① 全局透明门：估计噪声比信号低 30dB 以上就完全不动
//   ② 动态范围门：最近 1.1 秒能量起伏不到 12dB（=整段一直是内容）就不动手
// 这三个测试锁住"干净音乐不许变差"，另外两个锁住"有风扇声要真降"。

#[path = "../src/fx.rs"]
mod fx;

fn rms(v: &[f32]) -> f32 {
    if v.is_empty() {
        return 0.0;
    }
    (v.iter().map(|x| x * x).sum::<f32>() / v.len() as f32).sqrt()
}

fn run(sig: &[f32], mode: i32, rate: i32) -> Vec<f32> {
    let mut f = fx::Fx::new(mode, 1, rate);
    let mut out = f.process(sig, sig.len());
    out.extend(f.flush());
    out
}

fn db(a: f32, b: f32) -> f32 {
    20.0 * (b.max(1e-12) / a.max(1e-12)).log10()
}

fn tone_amp(v: &[f32], rate: f32, hz: f32) -> f32 {
    let w = 2.0 * std::f32::consts::PI * hz / rate;
    let (mut re, mut im) = (0.0f32, 0.0f32);
    for (i, x) in v.iter().enumerate() {
        let p = w * i as f32;
        re += x * p.cos();
        im -= x * p.sin();
    }
    2.0 * (re * re + im * im).sqrt() / v.len() as f32
}

/// 有起伏的音乐（0.8Hz 颤音 + 慢渐强渐弱），连续不断
fn make_music(n: usize, rate: f32) -> Vec<f32> {
    let mut v = vec![0f32; n];
    for i in 0..n {
        let t = i as f32 / rate;
        let env = 0.55 + 0.45 * (2.0 * std::f32::consts::PI * 0.8 * t).sin();
        v[i] = env
            * (0.28 * (2.0 * std::f32::consts::PI * 220.0 * t).sin()
                + 0.20 * (2.0 * std::f32::consts::PI * 440.0 * t).sin()
                + 0.12 * (2.0 * std::f32::consts::PI * 660.0 * t).sin()
                + 0.06 * (2.0 * std::f32::consts::PI * 1320.0 * t).sin());
    }
    v
}

fn noise(n: usize, seed: u32, amp: f32) -> Vec<f32> {
    let mut v = Vec::with_capacity(n);
    let mut s = seed;
    for _ in 0..n {
        s ^= s << 13;
        s ^= s >> 17;
        s ^= s << 5;
        v.push(((s as f32 / u32::MAX as f32) * 2.0 - 1.0) * amp);
    }
    v
}

/// 纯音乐过「去噪」档必须几乎无损
#[test]
fn t1_music_only_survives() {
    let rate = 48000f32;
    let n = (rate as usize) * 4;
    let music = make_music(n, rate);
    let out = run(&music, fx::FX_DENOISE, rate as i32);
    let s = n / 4;
    let e = n * 3 / 4;
    let a = rms(&music[s..e]);
    let b = rms(&out[s..e]);
    println!("[纯音乐] in={:.4} out={:.4} ({:+.2} dB)", a, b, db(a, b));
    for hz in [220.0f32, 440.0, 880.0, 1760.0] {
        let x = tone_amp(&music[s..e], rate, hz);
        let y = tone_amp(&out[s..e], rate, hz);
        println!("    {:>5}Hz: {:.4} -> {:.4} ({:+.2} dB)", hz, x, y, db(x, y));
        assert!(db(x, y) > -1.0, "{} Hz 被误伤了 {:.2} dB", hz, db(x, y));
    }
    assert!(db(a, b).abs() < 1.0, "纯音乐电平变了 {:.2} dB", db(a, b));
}

/// 「音乐段 + 只有风扇声的静音段」：静音段要压下去，音乐段要保住
#[test]
fn t2_fan_noise_suppressed_music_kept() {
    let rate = 48000f32;
    let n = (rate as usize) * 10;
    let mut sig = vec![0f32; n];
    for i in 0..n {
        let t = i as f32 / rate;
        let on = t < 3.0 || (t >= 5.0 && t < 8.0);
        if on {
            let env = 0.6 + 0.4 * (2.0 * std::f32::consts::PI * 0.5 * t).sin();
            sig[i] = env
                * (0.30 * (2.0 * std::f32::consts::PI * 220.0 * t).sin()
                    + 0.22 * (2.0 * std::f32::consts::PI * 440.0 * t).sin()
                    + 0.14 * (2.0 * std::f32::consts::PI * 880.0 * t).sin());
        }
    }
    let nz = noise(n, 999, 0.03);
    for i in 0..n {
        sig[i] += nz[i];
    }
    let out = run(&sig, fx::FX_DENOISE, rate as i32);
    let s = rate as usize;
    // 跳过 1.5 秒暖机
    let (q0, q1) = (3 * s + s / 10, 5 * s - s / 10);
    let (m0, m1) = (2 * s, 3 * s - s / 10);

    let qin = rms(&sig[q0..q1]);
    let qout = rms(&out[q0..q1]);
    let min_ = rms(&sig[m0..m1]);
    let mout = rms(&out[m0..m1]);
    println!(
        "[风扇降噪] 风扇段 {:.5} -> {:.5} ({:+.1} dB) | 音乐段 {:.4} -> {:.4} ({:+.2} dB)",
        qin,
        qout,
        db(qin, qout),
        min_,
        mout,
        db(min_, mout)
    );
    // 2026-12-04 激进档实测：低通风扇噪声降 7.7dB，音乐段 0.00dB（完全不碰）。
    // 不要再往上拉参数了：SEG_BIAS 已经 120、压制下限到 -24dB，
    // 再压只会把谱减的振铃抬上来，RMS 反而不降。
    assert!(db(qin, qout) < -7.0, "风扇只降了 {:.1} dB，不够", -db(qin, qout));
    assert!(db(min_, mout) > -2.0, "音乐段掉太多 {:.2} dB", db(min_, mout));
}

/// 44.1k 通路长度要基本不变
#[test]
fn t3_rate_44k() {
    let rate = 44100f32;
    let n = (rate as usize) * 4;
    let music = make_music(n, rate);
    let out = run(&music, fx::FX_DENOISE, rate as i32);
    let ratio = out.len() as f32 / n as f32;
    println!("[44.1k 通路] in={} out={} 长度比 {:.4}", n, out.len(), ratio);
    assert!(ratio > 0.95 && ratio < 1.10, "长度比不对：{}", ratio);
}

/// 用户抱怨过的「音量忽大忽小」：连续音乐里最深的 100ms 电平凹陷
#[test]
fn t4_no_pumping_on_continuous_music() {
    let rate = 48000f32;
    let n = (rate as usize) * 6;
    let music = make_music(n, rate);
    let out = run(&music, fx::FX_DENOISE, rate as i32);
    let win = rate as usize / 10;
    let skip = rate as usize / 2;
    let end = n.min(out.len());

    let mut ratios = Vec::new();
    let mut i = skip;
    while i + win < end {
        let a = rms(&music[i..i + win]);
        let b = rms(&out[i..i + win]);
        if a > 1e-4 {
            ratios.push(db(a, b));
        }
        i += win;
    }
    ratios.sort_by(|x, y| x.partial_cmp(y).unwrap());
    let worst = ratios.first().copied().unwrap_or(0.0);
    let median = ratios[ratios.len() / 2];
    println!("[凹陷] 最深 {:.1} dB，中位 {:+.1} dB，窗数 {}", worst, median, ratios.len());
    assert!(worst > -3.0, "出现深坑 {:.1} dB，听感会一抽一抽", worst);
    assert!(median.abs() < 1.0, "整体电平变了 {:.1} dB", median);
}
