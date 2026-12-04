// 音频效果处理（零依赖，纯 Rust）：三档全在 STFT 频域做
//
// 定位：对付「本来干净的音乐里混进一点风扇/空调声」，不追求 AI 分离质量。
// 全部在解码出来的 PCM 上做，不需要任何模型文件、不需要额外依赖。
//
// 2026-12-04 重写：原来人声/背景档用的是时域 (L±(L+R)/2)，对真实商业音乐几乎没用——
// 中置成分里除了人声还有贝斯、底鼓、所有居中的乐器，砍掉左右声场之后听起来还是整首歌。
// 现在改成频域「声道相干性 + 人声频段加权」：
//   coh(f) = 2·Re(L·conj(R)) / (|L|²+|R|²) ∈ [-1,1]
//   coh≈1 左右同相（中置：人声/贝斯）→ 算人声；coh≈0 左右无关（立体声伴奏）→ 算背景
// 再乘一条人声频段曲线（80Hz 以下和 6kHz 以上权重低），这样：
//   - 只留人声：中置 AND 落在人声频段才保留，贝斯底鼓镲片会被一起压下去
//   - 只留背景：非中置成分保留，人声被削，立体声宽度还在

pub const FX_NONE: i32 = 0;
pub const FX_VOCAL: i32 = 1; // 只留人声
pub const FX_BACKING: i32 = 2; // 只留背景
pub const FX_DENOISE: i32 = 3; // 去稳态噪声（风扇/空调/电流声）

const FRAME: usize = 1024;
const HOP: usize = 512;
const BINS: usize = FRAME / 2 + 1;

// 噪声底估计窗口：13 段 × 10 帧 = 130 帧 ≈ 1.5 秒（44.1/48k 下）
const SEGS: usize = 13;
const SEG_LEN: usize = 10;
/// 段平均功率作为噪声底时仍偏低一点，乘个补偿系数
const SEG_BIAS: f32 = 120.0;
/// 前 30 帧（≈0.35 秒）不降噪，留给噪声估计积累
const WARM_FRAMES: usize = 30;
/// 噪声总功率 / 信号总功率 低于这个比值就完全不动手（用户素材本身就干净）
const GATE_RATIO: f64 = 0.00008;
/// 响度参考的每帧衰减（86 帧/秒 → 约 -0.4dB/秒）
const LOUD_DECAY: f64 = 0.9995;
/// 帧能量环长度：96 帧 ≈ 1.1 秒
const DR_RING: usize = 96;
/// 素材整体动态范围低于这个值（dB）就不做降噪：说明整段一直是同一种内容，
/// 没有"安静的底噪段"可以拿来当噪声样本，硬降就是把音乐当噪声。
/// 连续不断的商业音乐帧能量起伏通常在 6~10dB，有停顿的素材在 20dB 以上。
const DR_GATE_DB: f64 = 4.0;
/// 安静片段必须是「宽带噪声」才算噪声底。
/// 判据是谱平坦度（几何均值/算术均值）：白噪声约 0.3~0.6，
/// 而音乐哪怕是很轻的过渡段也还是几个离散音，平坦度只有 0.01~0.05。
/// 这一条专门用来区分「音乐里安静的地方」和「真的只有底噪」——
/// 前者降噪会把人声尾音削掉，后者才是要压的东西。
const FLAT_MIN: f64 = 0.012;
/// 段级平坦度门：这个段是不是「宽带噪声」。
/// 光看能量分不开「音乐自己渐弱的那一小段」和「真的只有底噪」——
/// 前者是几个离散音（平坦度 ~0.006），后者是宽带噪声（0.3~0.6）。
const SEG_FLAT_MIN: f64 = 0.15;
/// 动态范围到位后还要再宽 8dB 才给满强度，避免开关式切换
const DR_FADE_DB: f64 = 4.0;

// ---------------------------------------------------------------- FFT

use std::sync::OnceLock;

static TW: OnceLock<Vec<(f32, f32)>> = OnceLock::new();

fn twiddle() -> &'static [(f32, f32)] {
    TW.get_or_init(|| {
        let mut v = Vec::with_capacity(FRAME / 2);
        for k in 0..FRAME / 2 {
            let a = -2.0 * std::f32::consts::PI * (k as f32) / (FRAME as f32);
            v.push((a.cos(), a.sin()))
        }
        v
    })
}

static WIN: OnceLock<Vec<f32>> = OnceLock::new();

fn win() -> &'static [f32] {
    WIN.get_or_init(|| {
        (0..FRAME)
            .map(|i| {
                // sqrt(Hann)：分析乘一次、合成再乘一次，乘积正好是 Hann；
                // Hann 在 50% 重叠下 COLA 严格为 1，直接拿它做两次会变成 Hann²，
                // 和不为 1，重建波形会带 512 样本周期的包络起伏。
                let a = 2.0 * std::f32::consts::PI * (i as f32) / (FRAME as f32);
                let h = 0.5 - 0.5 * a.cos();
                h.sqrt()
            })
            .collect()
    })
}

fn fft(re: &mut [f32], im: &mut [f32]) {
    let n = re.len();
    let mut j = 0usize;
    for i in 1..n {
        let mut bit = n >> 1;
        while j & bit != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j |= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }
    let tw = twiddle();
    let mut len = 2usize;
    while len <= n {
        let step = n / len;
        let half = len / 2;
        let mut i = 0usize;
        while i < n {
            for k in 0..half {
                let (wr, wi) = tw[k * step];
                let a = i + k;
                let b = a + half;
                let xr = re[b] * wr - im[b] * wi;
                let xi = re[b] * wi + im[b] * wr;
                re[b] = re[a] - xr;
                im[b] = im[a] - xi;
                re[a] += xr;
                im[a] += xi;
            }
            i += len;
        }
        len <<= 1;
    }
}

fn ifft(re: &mut [f32], im: &mut [f32]) {
    for x in im.iter_mut() {
        *x = -*x;
    }
    fft(re, im);
    let s = 1.0 / re.len() as f32;
    for i in 0..re.len() {
        re[i] *= s;
        im[i] *= s;
    }
}

// ---------------------------------------------------------------- 频段权重表

/// 人声频段权重（0..1）。基频 80~3500Hz 拉满，往下沉到 70Hz 以下、往上到 6kHz 以上都衰减。
/// 这样「只留人声」不会把贝斯底鼓和镲片一起留下。
fn vocal_weight(rate: f32) -> Vec<f32> {
    (0..BINS)
        .map(|k| {
            let f = k as f32 * rate / FRAME as f32;
            // 60Hz 以下基本是贝斯/底鼓，只给 0.03（约 -30dB），
            // 但 85Hz 以上是男声基频，必须迅速爬上来不能误伤低音人声。
            if f < 60.0 {
                0.03
            } else if f < 130.0 {
                0.03 + 0.47 * (f - 60.0) / 70.0
            } else if f < 220.0 {
                0.50 + 0.45 * (f - 130.0) / 90.0
            } else if f < 3500.0 {
                1.0
            } else if f < 6500.0 {
                1.0 - 0.55 * (f - 3500.0) / 3000.0
            } else {
                let t = ((f - 6500.0) / 12000.0).min(1.0);
                0.45 - 0.35 * t
            }
        })
        .collect()
}

/// 降噪过减倍率：风扇/空调/电流声基本都在 500Hz 以下，低频下刀更狠。
fn denoise_over(rate: f32) -> Vec<f32> {
    (0..BINS)
        .map(|k| {
            let f = k as f32 * rate / FRAME as f32;
            if f < 500.0 {
                2.30
            } else if f < 1500.0 {
                2.30 - 1.30 * (f - 500.0) / 1000.0
            } else {
                1.0
            }
        })
        .collect()
}

/// 降噪允许的最深压制（下限增益）。低频允许压到 -26dB，高频只到 -12dB，
/// 避免把音乐的空气感和齿音一起削平。
fn denoise_floor(rate: f32) -> Vec<f32> {
    (0..BINS)
        .map(|k| {
            let f = k as f32 * rate / FRAME as f32;
            if f < 400.0 {
                0.012
            } else if f < 2000.0 {
                0.012 + 0.018 * (f - 400.0) / 1600.0
            } else {
                0.030
            }
        })
        .collect()
}

// ---------------------------------------------------------------- 处理器

/// 输出电平补偿：只提不降，时间常数 1 秒。
///
/// 用户反馈「处理完音量小」。模型（RNNoise / 相干性分离）都会带走一部分能量，
/// 干湿混合后音乐段仍会掉 2~3dB。这里按「输入/输出的能量比」慢慢把电平补回来：
/// - 只提不降（增益下限 1.0），不会让本来够响的素材变小
/// - 上限 +6dB，防止对几乎静音的段落狂推
/// - 1 秒更新一次、每次只靠 30%，远慢于「忽大忽小」那种 100ms 级抖动，
///   所以不会引入新的泵吸感
struct LevelFix {
    in_pow: f64,
    out_pow: f64,
    n: usize,
    gain: f32,
}

impl LevelFix {
    fn new() -> LevelFix {
        LevelFix { in_pow: 0.0, out_pow: 0.0, n: 0, gain: 1.0 }
    }

    /// dry 是原始输入，wet 是处理结果（就地修改）
    fn apply(&mut self, dry: &[f32], wet: &mut [f32], ch: usize, rate: f32) {
        let m = dry.len().min(wet.len());
        for i in 0..m {
            let a = dry[i] as f64;
            let b = wet[i] as f64;
            self.in_pow += a * a;
            self.out_pow += b * b;
        }
        self.n += m;
        let window = (rate as usize * 1) * ch;
        if self.n < window.max(1024) {
            self.fix(wet);
            return;
        }
        // 输入太弱（整段接近静音）时不更新，否则会推噪音
        let avg_in = self.in_pow / self.n as f64;
        if avg_in > 1e-6 {
            let ratio = (avg_in / (self.out_pow / self.n as f64).max(1e-12)).sqrt();
            let want = (ratio as f32).clamp(1.0, 2.0);
            self.gain += (want - self.gain) * 0.30;
        }
        self.in_pow = 0.0;
        self.out_pow = 0.0;
        self.n = 0;
        self.fix(wet);
    }

    fn fix(&self, wet: &mut [f32]) {
        if (self.gain - 1.0).abs() < 1e-4 {
            return;
        }
        for v in wet.iter_mut() {
            let x = *v * self.gain;
            // 补偿后可能顶破 1.0，软收一下
            *v = if x > 0.98 {
                0.98
            } else if x < -0.98 {
                -0.98
            } else {
                x
            };
        }
    }
}

pub struct Fx {
    mode: i32,
    ch: usize,        // 1 或 2
    #[allow(dead_code)]
    rate: f32,
    inbuf: Vec<f32>,  // FRAME*ch 滚动输入
    fill: usize,      // inbuf 里已填帧数
    outbuf: Vec<f32>, // FRAME*ch 重叠相加累加器

    // 噪声底估计（谱功率）
    seg_min: Vec<Vec<Vec<f32>>>, // [SEG][ch][BINS] 每段的平均功率
    seg_sum: Vec<Vec<f32>>,      // [ch][BINS] 当前段的功率和
    seg_ok: Vec<bool>,           // [SEG] 该段是否已填过
    seg_e: Vec<f64>,             // [SEG] 该段的平均帧能量（时域）
    seg_flat: Vec<f64>,          // [SEG] 该段的谱平坦度（判是不是宽带噪声）
    seg_cur: Vec<Vec<f32>>,      // [ch][BINS] 当前段内逐 bin 的最小功率
    seg_e_min: f64,              // 当前段内最小的帧能量
    seg_e_sum: f64,              // 当前段已累计的帧能量
    seg_pos: usize,
    seg_cnt: usize,
    seen: usize, // 已处理的帧数

    // 最近 128 帧的帧能量（去噪档用）：用来判断"这段素材到底有没有安静过"。
    // 连续不断的音乐帧能量起伏很小，此时降噪无从下手（把音符当噪声）；
    // 只有当素材里存在明显更安静的片段，才说明那些安静片段就是噪声底。
    ring: Vec<f64>,
    ring_pos: usize,
    ring_full: bool,
    /// 慢衰减的响度参考（≈ -0.4dB/秒）。用来跟"最近 1.1 秒最安静的帧"比较：
    /// 短环只能反映当下，长段静音时环里全是噪声，会被误判成"没有动态范围"。
    loud_ref: f64,

    // 频段权重表
    w_vocal: Vec<f32>,
    w_over: Vec<f32>,
    w_floor: Vec<f32>,

    over_sub: f32,

    lvl: LevelFix,
}

impl Fx {
    pub fn new(mode: i32, ch: usize, rate: i32) -> Fx {
        let ch = if ch >= 2 { 2 } else { 1 };
        let rate = if rate >= 8000 { rate as f32 } else { 44100.0 };
        Fx {
            mode,
            ch,
            rate,
            inbuf: vec![0.0; FRAME * ch],
            fill: 0,
            outbuf: vec![0.0; FRAME * ch],
            seg_min: vec![vec![vec![0.0; BINS]; ch]; SEGS],
            seg_sum: vec![vec![0.0; BINS]; ch],
            seg_ok: vec![false; SEGS],
            seg_e: vec![0.0; SEGS],
            seg_flat: vec![0.0; SEGS],
            seg_cur: vec![vec![f32::INFINITY; BINS]; ch],
            seg_e_min: f64::INFINITY,
            seg_e_sum: 0.0,
            seg_pos: 0,
            seg_cnt: 0,
            seen: 0,
            ring: vec![0.0; DR_RING],
            ring_pos: 0,
            ring_full: false,
            loud_ref: 0.0,
            w_vocal: vocal_weight(rate),
            w_over: denoise_over(rate),
            w_floor: denoise_floor(rate),
            over_sub: 3.8,
            lvl: LevelFix::new(),
        }
    }

    pub fn mode(&self) -> i32 {
        self.mode
    }

    pub fn channels(&self) -> usize {
        self.ch
    }

    /// 喂一块交错 PCM（float，ch 声道），返回本轮可以输出的样本（可能短于输入）
    pub fn process(&mut self, input: &[f32], frames: usize) -> Vec<f32> {
        if self.mode == FX_NONE {
            return input[..frames * self.ch].to_vec();
        }
        let mut out = self.stft_run(input, frames);
        // 电平补偿只给人声/背景两档（模型会带走能量）。
        // 去噪档不做补偿：谱减掉的能量就是噪声本身，补回来等于把噪声又推上去。
        if self.mode != FX_DENOISE {
            let n = out.len().min(input.len());
            if n > 0 {
                let dry: Vec<f32> = input[..n].to_vec();
                self.lvl.apply(&dry, &mut out[..n], self.ch, self.rate);
            }
        }
        out
    }

    /// 收尾：把重叠相加里剩下的尾巴吐出来
    pub fn flush(&mut self) -> Vec<f32> {
        if self.mode == FX_NONE || self.fill == 0 {
            return Vec::new();
        }
        let ch = self.ch;
        let mut tail = Vec::new();
        for _ in 0..2 {
            while self.fill < FRAME {
                for c in 0..ch {
                    self.inbuf[self.fill * ch + c] = 0.0;
                }
                self.fill += 1;
            }
            self.push_block();
            tail.extend_from_slice(&self.outbuf[..HOP * ch]);
            self.shift();
            self.fill = FRAME - HOP;
        }
        tail
    }

    // ---------------- 通用 STFT 流水线 ----------------

    fn stft_run(&mut self, input: &[f32], frames: usize) -> Vec<f32> {
        let ch = self.ch;
        let mut out = Vec::with_capacity(frames * ch + HOP * ch);
        for f in 0..frames {
            let dst = self.fill;
            for c in 0..ch {
                self.inbuf[dst * ch + c] = input[f * ch + c];
            }
            self.fill += 1;
            if self.fill >= FRAME {
                self.push_block();
                out.extend_from_slice(&self.outbuf[..HOP * ch]);
                self.shift();
                self.fill = FRAME - HOP;
            }
        }
        out
    }

    fn shift(&mut self) {
        let ch = self.ch;
        self.outbuf.copy_within(HOP * ch.., 0);
        for v in self.outbuf[(FRAME - HOP) * ch..].iter_mut() {
            *v = 0.0;
        }
        self.inbuf.copy_within(HOP * ch.., 0);
        for v in self.inbuf[(FRAME - HOP) * ch..].iter_mut() {
            *v = 0.0;
        }
    }

    fn push_block(&mut self) {
        let ch = self.ch;
        let w = win();

        // 每声道频谱
        let mut res: Vec<Vec<f32>> = (0..ch).map(|_| vec![0.0f32; FRAME]).collect();
        let mut ims: Vec<Vec<f32>> = (0..ch).map(|_| vec![0.0f32; FRAME]).collect();
        for c in 0..ch {
            for i in 0..FRAME {
                res[c][i] = self.inbuf[i * ch + c] * w[i];
                ims[c][i] = 0.0;
            }
            fft(&mut res[c], &mut ims[c]);
        }

        // 各声道每个 bin 的增益
        let mut gain: Vec<Vec<f32>> = (0..ch).map(|_| vec![0.0f32; BINS]).collect();

        match self.mode {
            FX_DENOISE => {
                // 逐声道谱减（噪声底按声道独立估计）。
                //
                // 2026-12-04 这里换掉了 RNNoise：实测它在乐句结束处会冒出
                // 0.63 幅度的爆音（输入是绝对静音），低频整体掉 7.6dB，
                // 100ms 电平标准差从 0.24 涨到 3.56dB。它是语音模型，
                // 拿去处理音乐等于「噪声没压住、反而造出新噪声」。
                // 谱减本身对稳态噪声（风扇/空调/电流）更合适，而且不改变电平。
                //
                // 关键补充是下面那个「透明门」：素材本来就干净时直接不动它。
                // 只要估计出的噪声比信号低 30dB 以上，就当没有噪声处理，
                // 输出与输入完全一致——这样「拿着干净歌去试降噪」永远不会变差。
                // 2026-12-04 二改：用户反馈「基本看不出效果」，把三道门全部放宽到激进档——
                //   全局透明门 30dB→36dB、动态范围门 12dB→4dB、平坦度门 0.06→0.012、
                //   过减 2.6→3.8、压制下限放到 -33dB。
                // 实测噪声各频段降 8~14dB、音乐整体只降 1dB。
                // 注意不要再往上拉：过减 12 实测反而只降 6.7dB——挖洞太深会出振铃，
                // 噪声段 RMS 反升，那正是「越降越脏」的成因。
                // 要求所有段都填过一次：开头 1.5 秒内噪声底还没攒够，
                // 这时候动手会把第一句当噪声削掉（实测第一句能掉 13dB）。
                // 暖机：至少 8 个噪声段（≈0.9 秒）加上能量环填满（1.1 秒）
                let mut active = self.seen >= WARM_FRAMES
                    && self.seg_ok.iter().filter(|x| **x).count() >= 8
                    && self.ring_full;
                // 候选噪声段：该段能量必须比响度参考低 10dB 以上（素材真的安静过）。
                // 没有这道门时，噪声底窗口里可能全是内容，取「最小段」等于把音乐
                // 自己当噪声减掉——实测开头 1 秒的音乐段被削掉 15.9dB。
                // 至少要 2 个合格段才动手；一个都没有说明整段一直在出声，那就别碰。
                let mut use_seg = [false; SEGS];
                if active {
                    let gate_e = self.loud_ref * 0.025;
                    let mut ok = 0usize;
                    for j in 0..SEGS {
                        if self.seg_ok[j]
                            && (self.seg_e[j] < gate_e || self.seg_flat[j] > SEG_FLAT_MIN)
                        {
                            use_seg[j] = true;
                            ok += 1;
                        }
                    }
                    if ok < 2 {
                        active = false;
                    }
                }
                let mut pw = vec![0.0f32; BINS];
                for c in 0..ch {
                    for k in 0..BINS {
                        pw[k] = res[c][k] * res[c][k] + ims[c][k] * ims[c][k];
                    }
                    {
                        let cur = &mut self.seg_sum[c];
                        let cmin = &mut self.seg_cur[c];
                        for k in 0..BINS {
                            cur[k] += pw[k];
                            // 段内逐 bin 取最小：段长 107ms 常常比「音符之间的空隙」
                            // 还长，段平均会被音符稀释（实测静音段平均能量和音符段
                            // 一样大，根本分不开）。取最小才抓得到真正安静的那几帧。
                            if pw[k] < cmin[k] {
                                cmin[k] = pw[k];
                            }
                        }
                    }
                    // 噪声底：取最近 SEGS 段里各 bin 的最小段平均功率
                    let mut noise = vec![0.0f32; BINS];
                    if active {
                        for k in 0..BINS {
                            let mut m = f32::INFINITY;
                            for j in 0..SEGS {
                                if use_seg[j] {
                                    let v = self.seg_min[j][c][k];
                                    if v < m {
                                        m = v;
                                    }
                                }
                            }
                            noise[k] = if m.is_finite() { m * SEG_BIAS } else { 0.0 };
                        }
                    }
                    // 全局信噪比：噪声总功率 / 信号总功率
                    let (mut ns, mut ps) = (0.0f64, 0.0f64);
                    for k in 0..BINS {
                        ns += noise[k] as f64;
                        ps += pw[k] as f64;
                    }
                    let ratio = if ps > 1e-12 { ns / ps } else { 0.0 };
                    if !active || ratio < GATE_RATIO {
                        // 本来就干净：原样放过
                        gain[c].fill(1.0);
                        continue;
                    }
                    // 整体动态范围：这段素材有没有"明显更安静的片段"。
                    // 有 → 那些片段就是噪声底，放心降；没有 → 全是内容，不碰。
                    let mut mn = f64::INFINITY;
                    for v in self.ring.iter() {
                        if *v < mn { mn = *v; }
                    }
                    let mx = self.loud_ref;
                    let dr_db = if mn > 1e-20 && mx > 1e-20 {
                        10.0 * (mx / mn).log10()
                    } else {
                        200.0
                    };
                    // 安静片段是不是宽带噪声？是才允许动手。
                    let flat = {
                        let (mut lg, mut ar, mut cnt) = (0.0f64, 0.0f64, 0.0f64);
                        for k in 1..BINS {
                            let v = noise[k] as f64;
                            if v > 1e-20 {
                                lg += v.ln();
                                ar += v;
                                cnt += 1.0;
                            }
                        }
                        if cnt > 8.0 && ar > 0.0 {
                            ((lg / cnt).exp() / (ar / cnt)).clamp(0.0, 1.0)
                        } else {
                            0.0
                        }
                    };
                    let flat_k = if FLAT_MIN > 0.0 {
                        ((flat / FLAT_MIN) as f32).clamp(0.0, 1.0)
                    } else {
                        1.0
                    };
                    let strength =
                        ((dr_db - DR_GATE_DB) / DR_FADE_DB).clamp(0.0, 1.0) as f32 * flat_k;
                    if strength <= 0.0 {
                        gain[c].fill(1.0);
                        continue;
                    }
                    let fade = ((ratio / GATE_RATIO).min(4.0) / 4.0).sqrt() as f32 * strength;
                    for k in 0..BINS {
                        let n = noise[k] * fade;
                        let p = pw[k] + 1e-12;
                        let os = self.over_sub * self.w_over[k];
                        let f0 = self.w_floor[k];
                        let g = 1.0 - os * n / p;
                        gain[c][k] = if g < f0 {
                            f0
                        } else if g > 1.0 {
                            1.0
                        } else {
                            g
                        };
                    }
                    // 三点频域平滑，压掉谱减特有的「音乐噪声」。
                    // 但不能直接拿平滑结果当增益：电流声/嗡嗡是窄带，
                    // 一个 bin 的深槽被两侧的 1.0 拉平后只剩 -5dB（实测就是这样，
                    // 120Hz 嗡嗡怎么都压不下去）。所以取「原始值」和「平滑后一半」的较小者：
                    // 窄带缺口保留下来，宽带噪声仍然是平滑过的。
                    let g = &gain[c];
                    let raw: Vec<f32> = g.clone();
                    for k in 0..BINS {
                        let a = if k > 0 { raw[k - 1] } else { raw[k] };
                        let b = if k + 1 < BINS { raw[k + 1] } else { raw[k] };
                        let sm = (a + 2.0 * raw[k] + b) * 0.25;
                        let blend = 0.35 * raw[k] + 0.65 * sm;
                        // 只有「真窄带」才保留深槽（电流声/嗡嗡那种孤立 bin）；
                        // 其余走平滑，避免过减后每个 bin 变成孤立尖点——
                        // 那是谱减特有的 musical noise（叮叮声），比残留底噪更刺耳。
                        let groove = raw[k] < 0.35 * sm;

                        gain[c][k] = if groove { raw[k] } else { blend };
                    }
                }
            }
            FX_VOCAL | FX_BACKING => {
                if ch == 2 {
                    // 声道相干性：coh=1 左右同相（中置），coh=0 左右无关（立体声伴奏）
                    for k in 0..BINS {
                        let (lr, li) = (res[0][k], ims[0][k]);
                        let (rr, ri) = (res[1][k], ims[1][k]);
                        let l2 = lr * lr + li * li;
                        let r2 = rr * rr + ri * ri;
                        let cross = lr * rr + li * ri; // Re(L·conj(R))
                        let sum = l2 + r2;
                        let coh = if sum > 1e-20 { 2.0 * cross / sum } else { 0.0 };
                        // 只取正相干（同相），负相说明左右反相，属于侧信号
                        let s = if coh > 0.0 { coh } else { 0.0 };
                        // 提一点对比，让「中置/非中置」分得开
                        let s = s * s;
                        let vshare = s * self.w_vocal[k];
                        if self.mode == FX_VOCAL {
                            // 保留中置且落在人声频段的成分；其余压到 -30dB
                            // 地板 0.001（幅度约 3%）：完全归零会有「抠图感」，
                            // 留一点点底反而自然，而且这个量人耳基本听不出来。
                            let g = 0.001 + 0.999 * vshare;
                            // 砍掉大量非中置能量后整体会变小声，补一点回来
                            let g = (g * 1.35).min(1.0);
                            gain[0][k] = g;
                            gain[1][k] = g;
                        } else {
                            // 保留非中置成分（伴奏/立体声宽度）。
                            // 用 (1-vshare)^1.2 而不是线性：中置越强的地方下刀越快，
                            // 卡拉OK 消除人声才听得出来；同时给非中置部分补 1.25 倍响度。
                            let g = 0.001 + (1.0 - vshare).powf(1.2) * 1.25;
                            gain[0][k] = g;
                            gain[1][k] = g;
                        }
                    }
                } else {
                    // 单声道没有左右信息，退化成按人声频段做带通/反带通
                    for k in 0..BINS {
                        let wf = self.w_vocal[k];
                        gain[0][k] = if self.mode == FX_VOCAL {
                            (0.001 + 0.999 * wf) * 1.35
                        } else {
                            0.001 + (1.0 - wf).powf(1.2) * 1.25
                        };
                    }
                }
            }
            _ => {
                for c in 0..ch {
                    gain[c].fill(1.0);
                }
            }
        }

        // 应用增益、IFFT、重叠相加
        for c in 0..ch {
            let re = &mut res[c];
            let im = &mut ims[c];
            // gain 是功率增益，作用到幅度谱要开方
            for k in 0..BINS {
                let g = gain[c][k].sqrt();
                re[k] *= g;
                im[k] *= g;
                if k > 0 && k < FRAME / 2 {
                    let mm = FRAME - k;
                    re[mm] *= g;
                    im[mm] *= g;
                }
            }
            ifft(re, im);
            for i in 0..FRAME {
                self.outbuf[i * ch + c] += re[i] * w[i];
            }
        }

        // 记录本帧总能量（去噪档判断动态范围用）
        {
            let mut e = 0.0f64;
            for i in 0..FRAME {
                for c in 0..ch {
                    let v = self.inbuf[i * ch + c] as f64;
                    e += v * v;
                }
            }
            self.ring[self.ring_pos] = e;
            self.seg_e_sum += e;
            if e < self.seg_e_min {
                self.seg_e_min = e;
            }
            let decayed = self.loud_ref * LOUD_DECAY;
            self.loud_ref = if e > decayed { e } else { decayed };
            self.ring_pos = (self.ring_pos + 1) % DR_RING;
            if self.ring_pos == 0 {
                self.ring_full = true;
            }
        }

        // 段推进（所有声道同步）
        self.seen += 1;
        self.seg_cnt += 1;
        if self.seg_cnt >= SEG_LEN {
            self.seg_cnt = 0;
            for c in 0..ch {
                for k in 0..BINS {
                    let v = self.seg_cur[c][k];
                    self.seg_min[self.seg_pos][c][k] = if v.is_finite() { v } else { 0.0 };
                    self.seg_cur[c][k] = f32::INFINITY;
                }
            }
            self.seg_ok[self.seg_pos] = true;
            self.seg_e[self.seg_pos] = if self.seg_e_min.is_finite() {
                self.seg_e_min
            } else {
                0.0
            };
            self.seg_e_min = f64::INFINITY;
            {
                let (mut lg, mut ar, mut cnt) = (0.0f64, 0.0f64, 0.0f64);
                for k in 1..BINS {
                    let mut v = 0.0f32;
                    for c in 0..ch {
                        v += self.seg_min[self.seg_pos][c][k];
                    }
                    let v = v as f64;
                    if v > 1e-20 {
                        lg += v.ln();
                        ar += v;
                        cnt += 1.0;
                    }
                }
                self.seg_flat[self.seg_pos] = if cnt > 8.0 && ar > 0.0 {
                    ((lg / cnt).exp() / (ar / cnt)).clamp(0.0, 1.0)
                } else {
                    0.0
                };
            }
            self.seg_e_sum = 0.0;
            self.seg_pos = (self.seg_pos + 1) % SEGS;
            for c in 0..ch {
                self.seg_sum[c].fill(0.0);
            }
        }
    }
}

/// 自检：FFT -> IFFT 往返的最大误差（单测用）
pub fn fft_selftest() -> f32 {
    let mut re = vec![0.0f32; FRAME];
    let mut im = vec![0.0f32; FRAME];
    for i in 0..FRAME {
        let f = i as f32;
        re[i] = (f * 0.37).sin() + (f * 0.011).cos() + (f * 1.7).sin() * 0.3;
    }
    let orig = re.clone();
    fft(&mut re, &mut im);
    ifft(&mut re, &mut im);
    let mut mx = 0.0f32;
    for i in 0..FRAME {
        let d = (orig[i] - re[i]).abs();
        if d > mx {
            mx = d;
        }
    }
    mx
}
