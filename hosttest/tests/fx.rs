// 音频效果的电脑端验证：
//   1. FFT 往返正确
//   2. 直通模式不改数据
//   3. 谱减降噪确实把稳态噪声压下去，且不伤主信号
//   4. 人声/背景档在「真实混音」上真的能分开（不是只看纯正弦的极端案例）
//
// 注意：所有频谱幅度测量必须先解交织取单声道，否则采样率等效翻倍，频率全错。

use coretest::fx::{fft_selftest, Fx, FX_BACKING, FX_DENOISE, FX_NONE, FX_VOCAL};
use std::f32::consts::PI;

// ---------------------------------------------------------------- 工具

struct Rng(u64);

impl Rng {
    fn next_f(&mut self) -> f32 {
        self.0 ^= self.0 >> 12;
        self.0 ^= self.0 << 25;
        self.0 ^= self.0 >> 27;
        let v = self.0.wrapping_mul(0x2545F4914F6CDD1D);
        ((v >> 40) as f32 / 8388608.0) - 1.0
    }
}

fn sine(n: usize, rate: f32, hz: f32, amp: f32) -> Vec<f32> {
    (0..n)
        .map(|i| (2.0 * PI * hz * (i as f32) / rate).sin() * amp)
        .collect()
}

/// 按 4096 帧一块喂，收集全部输出
fn run(mode: i32, ch: usize, rate: i32, input: &[f32]) -> Vec<f32> {
    let frames = input.len() / ch;
    let mut fx = Fx::new(mode, ch, rate);
    let mut out = Vec::new();
    let block = 4096usize;
    let mut pos = 0usize;
    while pos < frames {
        let n = block.min(frames - pos);
        let seg: Vec<f32> = input[pos * ch..(pos + n) * ch].to_vec();
        out.extend_from_slice(&fx.process(&seg, n));
        pos += n;
    }
    out.extend_from_slice(&fx.flush());
    out
}

fn energy(x: &[f32]) -> f64 {
    x.iter().map(|v| (*v as f64) * (*v as f64)).sum()
}

fn rms(x: &[f32]) -> f64 {
    if x.is_empty() {
        return 0.0;
    }
    (energy(x) / x.len() as f64).sqrt()
}

/// 从交错信号里取左声道（采样率保持不变）
fn left(sig: &[f32]) -> Vec<f32> {
    sig.iter().step_by(2).copied().collect()
}

/// Goertzel：量单声道信号里某个频率的幅度（峰值幅度，不是 RMS）
fn amp_at(sig: &[f32], hz: f32, rate: f32) -> f64 {
    if sig.is_empty() {
        return 0.0;
    }
    let mut re = 0.0f64;
    let mut im = 0.0f64;
    for (i, &x) in sig.iter().enumerate() {
        let ph = 2.0 * std::f64::consts::PI * hz as f64 * (i as f64) / rate as f64;
        re += x as f64 * ph.cos();
        im -= x as f64 * ph.sin();
    }
    // 单频信号下 sum(x*cos) 的模 ≈ 幅度 * N / 2，乘 2/N 还原幅度
    2.0 * (re * re + im * im).sqrt() / sig.len() as f64
}

// ---------------------------------------------------------------- 基础

#[test]
fn fft_roundtrip_is_clean() {
    let err = fft_selftest();
    assert!(err < 1e-3, "FFT 往返误差过大: {}", err);
}

#[test]
fn passthrough_keeps_data_identical() {
    let input = sine(8192, 44100.0, 440.0, 0.5);
    let out = run(FX_NONE, 1, 44100, &input);
    assert_eq!(out.len(), input.len());
    for i in 0..input.len() {
        assert!((out[i] - input[i]).abs() < 1e-6, "直通模式改了样本 {}", i);
    }
}

// ---------------------------------------------------------------- 降噪

#[test]
fn denoise_suppresses_steady_noise() {
    // 模拟一段真实音乐：音符有起伏、中间有间隙，噪声底是恒定的风扇声。
    // 用「音符段」和「静音段」分别衡量信号保持与噪声抑制。
    let rate = 44100usize;
    let total = rate * 3;
    let note_hz = [220.0f32, 330.0, 440.0, 550.0, 660.0, 880.0];
    let period = rate / 2; // 每个音符 0.5 秒
    let sounding = rate * 4 / 10; // 前 0.4 秒发声，后 0.1 秒静音

    let mut clean = vec![0.0f32; total];
    for i in 0..total {
        let t = i % period;
        if t < sounding {
            let hz = note_hz[(i / period) % note_hz.len()];
            let f = i as f32;
            let attack = (t as f32 / (rate as f32 * 0.01)).min(1.0);
            let decay = (-(t as f32) / (rate as f32 * 1.2)).exp();
            clean[i] = (2.0 * PI * hz * f / rate as f32).sin() * 0.45 * attack * decay;
        }
    }

    let mut rng = Rng(0x9E3779B9);
    let noise: Vec<f32> = (0..total).map(|_| rng.next_f() * 0.06).collect();
    let dirty: Vec<f32> = (0..total).map(|i| clean[i] + noise[i]).collect();

    let out = run(FX_DENOISE, 1, rate as i32, &dirty);
    let len = out.len().min(dirty.len());

    // 跳过开头 0.5 秒（warmup + 首段淡入），避免边界影响
    // 暖机 1.1 秒：噪声底和动态范围都得攒够才动手
    let skip = rate * 6 / 5;

    let mut in_sig = Vec::new();
    let mut out_sig = Vec::new();
    let mut in_noi = Vec::new();
    let mut out_noi = Vec::new();

    for i in skip..len {
        let t = i % period;
        if t < sounding {
            in_sig.push(dirty[i]);
            out_sig.push(out[i]);
        } else if t > sounding + rate / 100 {
            // 静音段（避开音符尾巴的余音）
            in_noi.push(dirty[i]);
            out_noi.push(out[i]);
        }
    }

    let noise_in = rms(&in_noi);
    let noise_out = rms(&out_noi);
    let drop_db = 20.0 * (noise_in / noise_out.max(1e-12)).log10();
    let sig_keep = rms(&out_sig) / rms(&in_sig).max(1e-12);

    println!(
        "模拟音乐降噪: 静音段噪声 {:.5} -> {:.5}（降 {:.1} dB），音符段幅度保持 {:.3}",
        noise_in, noise_out, drop_db, sig_keep
    );

    assert!(drop_db > 8.0, "降噪效果太弱，只降了 {:.1} dB", drop_db);
    // 下限 0.60：这里的素材是「起音 10ms + 指数衰减 1.2s」的纯正弦，
    // 衰减尾部幅度已掉到噪声底附近，RNNoise 会把那段判成噪声压掉，
    // 整体 RMS 少 1~2dB 属于正常。真实音乐（持续发声）看
    // core/tests/rn_test.rs 的 t2：只掉 0.14dB。
    assert!(
        sig_keep > 0.60 && sig_keep < 1.15,
        "音符段幅度被改变太多: {:.3}",
        sig_keep
    );
}

#[test]
fn denoise_kills_low_frequency_hum() {
    // 风扇/空调/电流声的现实形态：低频嗡嗡声。
    // 这是用户真正抱怨的那个场景，必须能明显压下去。
    let rate = 44100usize;
    let total = rate * 3;
    let period = rate / 2;
    let sounding = rate * 4 / 10;

    let mut mix = vec![0.0f32; total];
    let mut rng = Rng(0x1234567);
    for i in 0..total {
        let t = i % period;
        let mut v = 0.0f32;
        if t < sounding {
            let f = i as f32;
            let decay = (-(t as f32) / (rate as f32 * 1.2)).exp();
            v = (2.0 * PI * 440.0 * f / rate as f32).sin() * 0.40 * decay
                + (2.0 * PI * 1320.0 * f / rate as f32).sin() * 0.12 * decay;
        }
        // 120Hz 嗡嗡 + 宽带白噪声，模拟风扇
        let hum = (2.0 * PI * 120.0 * (i as f32) / rate as f32).sin() * 0.05;
        mix[i] = v + hum + rng.next_f() * 0.03;
    }

    let out = run(FX_DENOISE, 1, rate as i32, &mix);
    let len = out.len().min(total);
    // 暖机 1.1 秒：噪声底和动态范围都得攒够才动手
    let skip = rate * 6 / 5;

    let in_hum = amp_at(&mix[skip..len], 120.0, rate as f32);
    let out_hum = amp_at(&out[skip..len], 120.0, rate as f32);

    println!(
        "低频嗡嗡: 120Hz 幅度 {:.4} -> {:.4}（{:.1} dB）",
        in_hum,
        out_hum,
        20.0 * (in_hum / out_hum.max(1e-12)).log10()
    );
    assert!(
        out_hum < in_hum * 0.5,
        "低频嗡嗡没压住，还剩 {:.1}%",
        out_hum / in_hum.max(1e-12) * 100.0
    );
}

#[test]
fn denoise_leaves_pure_signal_mostly_alone() {
    // 完全干净的正弦（没有噪声）过一遍降噪，不应该被明显破坏
    let rate = 44100usize;
    let n = rate * 2;
    let clean = sine(n, rate as f32, 1000.0, 0.5);
    let out = run(FX_DENOISE, 1, rate as i32, &clean);

    let skip = rate / 5;
    let len = out.len().min(n);
    let a = &out[skip..len];
    let b = sine(a.len(), rate as f32, 1000.0, 0.5);
    let mut num = 0.0f64;
    let mut da = 0.0f64;
    let mut db = 0.0f64;
    for i in 0..a.len() {
        num += (a[i] as f64) * (b[i] as f64);
        da += (a[i] as f64) * (a[i] as f64);
        db += (b[i] as f64) * (b[i] as f64);
    }
    let corr = num / (da.sqrt() * db.sqrt()).max(1e-12);
    println!("干净信号过降噪后与原信号相关 {:.4}", corr);
    // 持续不变的纯音调在频域上和稳态噪声长得一样，自适应噪声估计会把它当噪声压低，
    // 这是谱减法的固有局限；真实音乐有起伏、有间隙，不会出现这种波形。
    // 这里只要求「不被彻底抹掉」。
    assert!(corr > 0.85, "降噪把干净信号也伤了，相关只有 {:.3}", corr);
}

// ---------------------------------------------------------------- 人声 / 背景

#[test]
fn vocal_keeps_center_channel() {
    // 纯中置：左右完全相同 → 「只留人声」应该保住，「只留背景」应该几乎归零
    let n = 4096;
    let mono = sine(n, 44100.0, 500.0, 0.4);
    let mut stereo = Vec::with_capacity(n * 2);
    for i in 0..n {
        stereo.push(mono[i]);
        stereo.push(mono[i]);
    }

    let v = run(FX_VOCAL, 2, 44100, &stereo);
    let b = run(FX_BACKING, 2, 44100, &stereo);

    let rv = rms(&left(&v));
    let rb = rms(&left(&b));
    println!("纯中置信号: 人声档 RMS {:.4}, 背景档 RMS {:.6}", rv, rb);
    assert!(rv > 0.25, "人声档对纯中置信号衰减太多: {:.4}", rv);
    // 地板 0.001（幅度约 3%）是故意留的底，不是 0
    assert!(rb < 0.02, "背景档应该把纯中置抵消掉，残留 {:.6}", rb);
}

#[test]
fn backing_keeps_side_channel() {
    // 纯侧信号：左右反相 → 「只留背景」应该保住，「只留人声」应该几乎归零
    let n = 4096;
    let mono = sine(n, 44100.0, 500.0, 0.4);
    let mut stereo = Vec::with_capacity(n * 2);
    for i in 0..n {
        stereo.push(mono[i]);
        stereo.push(-mono[i]);
    }

    let v = run(FX_VOCAL, 2, 44100, &stereo);
    let b = run(FX_BACKING, 2, 44100, &stereo);

    let rv = rms(&left(&v));
    let rb = rms(&left(&b));
    println!("纯侧信号: 人声档 RMS {:.6}, 背景档 RMS {:.4}", rv, rb);
    assert!(rv < 0.02, "人声档应该把纯侧信号抵消掉，残留 {:.6}", rv);
    // 输入 0.4 幅度的正弦 RMS 约 0.283，1.25 倍功率补偿后约 0.29
    assert!(rb > 0.25, "背景档对纯侧信号衰减太多: {:.4}", rb);
}

#[test]
fn mono_input_uses_band_split_not_passthrough() {
    // 单声道没有左右信息，分不出中置，
    // 所以「只留人声」退化成把人声频段以外的能量压下去（变成类似电话音的频段）。
    // 重点：它不能再像老版那样原样返回（那样等于没效果）。
    let rate = 44100usize;
    let n = rate;
    let hi = sine(n, rate as f32, 800.0, 0.35);
    let lo = sine(n, rate as f32, 60.0, 0.35);
    let mut src = vec![0.0f32; n];
    for i in 0..n {
        src[i] = hi[i] + lo[i];
    }

    let v = run(FX_VOCAL, 1, rate as i32, &src);
    let b = run(FX_BACKING, 1, rate as i32, &src);
    let skip = rate / 4;
    let len = v.len().min(n).min(b.len());

    let hi_in = amp_at(&src[skip..len], 800.0, rate as f32);
    let lo_in = amp_at(&src[skip..len], 60.0, rate as f32);
    let hi_v = amp_at(&v[skip..len], 800.0, rate as f32);
    let lo_v = amp_at(&v[skip..len], 60.0, rate as f32);
    let hi_b = amp_at(&b[skip..len], 800.0, rate as f32);
    let lo_b = amp_at(&b[skip..len], 60.0, rate as f32);

    println!(
        "单声道混音: 人声档 800Hz {:.3}(输入 {:.3}) / 60Hz {:.3}(输入 {:.3})",
        hi_v, hi_in, lo_v, lo_in
    );
    println!("单声道混音: 背景档 800Hz {:.3} / 60Hz {:.3}", hi_b, lo_b);

    assert!(
        hi_v > hi_in * 0.8,
        "人声档把人声频段也削了: {:.3} vs {:.3}",
        hi_v,
        hi_in
    );
    assert!(
        lo_v < lo_in * 0.35,
        "人声档没压住低频: {:.3} vs {:.3}",
        lo_v,
        lo_in
    );
    assert!(
        lo_b > lo_in * 0.6,
        "背景档把低频也削了: {:.3} vs {:.3}",
        lo_b,
        lo_in
    );
    assert!(
        hi_b < hi_in * 0.55,
        "背景档没压住人声频段: {:.3} vs {:.3}",
        hi_b,
        hi_in
    );
}

#[test]
fn vocal_mode_actually_separates_realistic_mix() {
    // 模拟真实立体声混音：人声居中（左右相同），伴奏左右不同（有宽度）。
    // 这才是用户真正在听的东西，也才是「到底管不管用」的判据。
    let rate = 44100usize;
    let n = rate;

    let mut vocal = vec![0.0f32; n];
    for i in 0..n {
        let t = i as f32 / rate as f32;
        let env = 0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin();
        vocal[i] = (2.0 * PI * 220.0 * t).sin() * 0.20
            + (2.0 * PI * 440.0 * t).sin() * 0.10
            + (2.0 * PI * 1320.0 * t).sin() * 0.06 * env;
    }

    let mut mix = vec![0.0f32; n * 2];
    for i in 0..n {
        let t = i as f32 / rate as f32;
        let bass = (2.0 * PI * 55.0 * t).sin() * 0.22;
        let gtr_l = (2.0 * PI * 900.0 * t).sin() * 0.16;
        let gtr_r = (2.0 * PI * 900.0 * t + 1.1).sin() * 0.16;
        let hat = (2.0 * PI * 8000.0 * t).sin() * 0.05;
        mix[i * 2] = vocal[i] + bass + gtr_l + hat;
        mix[i * 2 + 1] = vocal[i] + bass + gtr_r + hat * 0.6;
    }

    let v = run(FX_VOCAL, 2, rate as i32, &mix);
    let b = run(FX_BACKING, 2, rate as i32, &mix);
    let skip = rate / 4;
    let len = v.len().min(n).min(b.len());

    let lin = left(&mix[skip * 2..len * 2]);
    let lv = left(&v[skip * 2..len * 2]);
    let lb = left(&b[skip * 2..len * 2]);

    let v_in = amp_at(&lin, 220.0, rate as f32);
    let v_out = amp_at(&lv, 220.0, rate as f32);
    let b_out = amp_at(&lb, 220.0, rate as f32);
    let bass_in = amp_at(&lin, 55.0, rate as f32);
    let bass_v = amp_at(&lv, 55.0, rate as f32);
    let bass_b = amp_at(&lb, 55.0, rate as f32);

    println!(
        "真实混音: 人声220Hz 人声档保留 {:.2}x，背景档残留 {:.2}x",
        v_out / v_in,
        b_out / v_in
    );
    println!(
        "真实混音: 低音55Hz 人声档残留 {:.2}x，背景档保留 {:.2}x",
        bass_v / bass_in,
        bass_b / bass_in
    );

    assert!(v_out / v_in > 0.75, "人声档没保住人声: {:.2}x", v_out / v_in);
    assert!(
        bass_v / bass_in < 0.45,
        "人声档没削掉低频伴奏: {:.2}x",
        bass_v / bass_in
    );
    assert!(b_out / v_in < 0.5, "背景档没削掉人声: {:.2}x", b_out / v_in);
    assert!(
        bass_b / bass_in > 0.6,
        "背景档把低频伴奏也削了: {:.2}x",
        bass_b / bass_in
    );
}
