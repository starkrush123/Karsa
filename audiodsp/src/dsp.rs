//! Real-time audio DSP kernels for resampling, speech equalization, and PCM mixing.

#[cfg(target_arch = "aarch64")]
use core::arch::aarch64::{
    vaddvq_f32, vceqq_f32, vcvtq_f32_s32, vdupq_n_f32, vfmaq_f32, vld1_s16, vld1q_f32, vld2q_f32,
    vmaxq_f32, vminq_f32, vmovl_s16, vmulq_n_f32, vreinterpretq_f32_u32, vreinterpretq_u32_f32,
    vandq_u32, vst1q_f32,
};

pub const HALF_TAPS: usize = 16;
pub const TAPS: usize = HALF_TAPS * 2;
pub const PHASES: usize = 256;
const DENORMAL: f32 = 1e-20;
const EFFECTS: usize = 3;
const CROSSOVER_BIQUADS: usize = 9;
const MAX_EQ_CHANNELS: usize = 8;

/// Renders [out_frames] frames of 32-tap Kaiser-windowed sinc resampling into [out].
#[allow(clippy::too_many_arguments)]
pub fn render_sinc(
    input: &[f32],
    buffer_frames: usize,
    channels: usize,
    in_rate: i64,
    out_rate: i64,
    dropped: i64,
    start_out_index: i64,
    kernel_flat: &[f32],
    out: &mut [f32],
    out_frames: usize,
) -> bool {
    if out_frames == 0 {
        return true;
    }
    if channels == 0
        || in_rate <= 0
        || out_rate <= 0
        || kernel_flat.len() != PHASES * TAPS
        || input.len() < buffer_frames.saturating_mul(channels)
        || out.len() < out_frames.saturating_mul(channels)
    {
        return false;
    }

    // Validate the full index range before entering the hot loop.
    let last_out_index = match start_out_index.checked_add((out_frames - 1) as i64) {
        Some(v) => v,
        None => return false,
    };
    let first_center = HALF_TAPS as i64 + start_out_index.saturating_mul(in_rate) / out_rate - dropped;
    let last_center = HALF_TAPS as i64 + last_out_index.saturating_mul(in_rate) / out_rate - dropped;
    let min_first = first_center - (HALF_TAPS as i64) + 1;
    let max_end = last_center + (HALF_TAPS as i64) + 1;
    if min_first < 0 || max_end > buffer_frames as i64 {
        return false;
    }

    for frame in 0..out_frames {
        let out_index = start_out_index + frame as i64;
        let scaled = out_index * in_rate;
        let center = (HALF_TAPS as i64 + scaled / out_rate - dropped) as usize;
        let phase = ((scaled % out_rate) * PHASES as i64 / out_rate) as usize;
        let taps = &kernel_flat[phase * TAPS..(phase + 1) * TAPS];
        let first = center + 1 - HALF_TAPS;

        if channels == 1 {
            out[frame] = dot32_mono(&input[first..first + TAPS], taps);
        } else if channels == 2 {
            let (l, r) = dot32_stereo(&input[first * 2..(first + TAPS) * 2], taps);
            out[frame * 2] = l;
            out[frame * 2 + 1] = r;
        } else {
            for c in 0..channels {
                let mut sum = 0.0f32;
                let mut idx = first * channels + c;
                for &tap in taps {
                    sum += tap * input[idx];
                    idx += channels;
                }
                out[frame * channels + c] = sum;
            }
        }
    }
    true
}

#[inline]
fn dot32_mono(samples: &[f32], taps: &[f32]) -> f32 {
    #[cfg(target_arch = "aarch64")]
    {
        // SAFETY: Caller sliced both inputs to exactly TAPS (32) elements, and aarch64 mandates NEON.
        unsafe {
            let mut acc0 = vdupq_n_f32(0.0);
            let mut acc1 = vdupq_n_f32(0.0);
            let s_ptr = samples.as_ptr();
            let t_ptr = taps.as_ptr();
            let mut i = 0usize;
            while i < TAPS {
                acc0 = vfmaq_f32(acc0, vld1q_f32(s_ptr.add(i)), vld1q_f32(t_ptr.add(i)));
                acc1 = vfmaq_f32(acc1, vld1q_f32(s_ptr.add(i + 4)), vld1q_f32(t_ptr.add(i + 4)));
                i += 8;
            }
            vaddvq_f32(acc0) + vaddvq_f32(acc1)
        }
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        let mut sum = 0.0f32;
        for i in 0..TAPS {
            sum += samples[i] * taps[i];
        }
        sum
    }
}

#[inline]
fn dot32_stereo(samples: &[f32], taps: &[f32]) -> (f32, f32) {
    #[cfg(target_arch = "aarch64")]
    {
        // SAFETY: Caller sliced samples to 64 floats and taps to 32 floats; aarch64 mandates NEON.
        unsafe {
            let mut acc_l = vdupq_n_f32(0.0);
            let mut acc_r = vdupq_n_f32(0.0);
            let s_ptr = samples.as_ptr();
            let t_ptr = taps.as_ptr();
            let mut i = 0usize;
            while i < TAPS {
                let pair = vld2q_f32(s_ptr.add(i * 2));
                let t = vld1q_f32(t_ptr.add(i));
                acc_l = vfmaq_f32(acc_l, pair.0, t);
                acc_r = vfmaq_f32(acc_r, pair.1, t);
                i += 4;
            }
            (vaddvq_f32(acc_l), vaddvq_f32(acc_r))
        }
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        let mut sum_l = 0.0f32;
        let mut sum_r = 0.0f32;
        for i in 0..TAPS {
            let tap = taps[i];
            sum_l += samples[i * 2] * tap;
            sum_r += samples[i * 2 + 1] * tap;
        }
        (sum_l, sum_r)
    }
}

#[inline]
fn biquad_step(sample: f32, coeffs: &[f32], state: &mut [f32]) -> f32 {
    let out = coeffs[0] * sample
        + coeffs[1] * state[0]
        + coeffs[2] * state[1]
        - coeffs[3] * state[2]
        - coeffs[4] * state[3];
    state[1] = state[0];
    state[0] = sample;
    state[3] = state[2];
    state[2] = out;
    out
}

#[inline]
fn flush_biquad_states(states: &mut [f32]) {
    let mut i = 0usize;
    while i + 3 < states.len() {
        if states[i + 2].abs() < DENORMAL {
            states[i + 2] = 0.0;
        }
        if states[i + 3].abs() < DENORMAL {
            states[i + 3] = 0.0;
        }
        i += 4;
    }
}

#[inline]
fn compressor_gain(peak: f32, params: &[f32], state: &mut [f32]) -> f32 {
    if params[0] <= 0.0 {
        return 1.0;
    }
    let threshold = params[1];
    let exponent = params[2];
    let gain = params[3];
    let attack = params[4];
    let release = params[5];
    let level = peak.max(state[0] * release);
    state[0] = level;
    let target = if level > threshold {
        (threshold / level).powf(exponent)
    } else {
        1.0
    };
    let reduction = if target < state[1] {
        target + (state[1] - target) * attack
    } else {
        target
    };
    state[1] = reduction;
    reduction * gain
}

/// Applies multi-band EQ, 3-band Linkwitz-Riley compression, and peak limiting in place.
#[allow(clippy::too_many_arguments)]
pub fn process_equalizer(
    samples: &mut [f32],
    channels: usize,
    band_coeffs: &[f32],
    band_state: &mut [f32],
    compress: bool,
    crossover_coeffs: &[f32],
    crossover_state: &mut [f32],
    comp_params: &[f32],
    comp_state: &mut [f32],
    limit: bool,
    limiter_release: f32,
    limiter_ceiling: f32,
    limiter_state: &mut [f32],
) -> bool {
    if channels == 0 || channels > MAX_EQ_CHANNELS {
        return false;
    }
    if band_coeffs.len() % 5 != 0 {
        return false;
    }
    let num_bands = band_coeffs.len() / 5;
    if band_state.len() != num_bands * channels * 4 {
        return false;
    }
    if compress
        && (crossover_coeffs.len() != CROSSOVER_BIQUADS * 5
            || crossover_state.len() != CROSSOVER_BIQUADS * channels * 4
            || comp_params.len() != EFFECTS * 6
            || comp_state.len() != EFFECTS * 2)
    {
        return false;
    }
    if limit && limiter_state.is_empty() {
        return false;
    }
    if num_bands == 0 && !compress {
        return true;
    }

    let frames = samples.len() / channels;
    let mut ranges = [0.0f32; EFFECTS * MAX_EQ_CHANNELS];
    let mut limiter_gain = if limit { limiter_state[0] } else { 1.0 };

    for frame in 0..frames {
        let start = frame * channels;
        if num_bands > 0 {
            for ch in 0..channels {
                let mut sample = samples[start + ch];
                for b in 0..num_bands {
                    let c = &band_coeffs[b * 5..b * 5 + 5];
                    let s_off = (b * channels + ch) * 4;
                    sample = biquad_step(sample, c, &mut band_state[s_off..s_off + 4]);
                }
                samples[start + ch] = sample;
            }
        }

        if compress {
            let mut bass_peak = 0.0f32;
            let mut voice_peak = 0.0f32;
            let mut treble_peak = 0.0f32;
            for ch in 0..channels {
                let sample = samples[start + ch];
                // Crossover order: bassLow0, bassLow1, bassHigh0, bassHigh1,
                // voiceLow0, voiceLow1, voiceHigh0, voiceHigh1, bassAllPass.
                let mut step_x = |idx: usize, x: f32| -> f32 {
                    let c = &crossover_coeffs[idx * 5..idx * 5 + 5];
                    let s_off = (idx * channels + ch) * 4;
                    biquad_step(x, c, &mut crossover_state[s_off..s_off + 4])
                };
                let b0 = step_x(0, sample);
                let b1 = step_x(1, b0);
                let bass = step_x(8, b1);
                let h0 = step_x(2, sample);
                let rest = step_x(3, h0);
                let v0 = step_x(4, rest);
                let voice = step_x(5, v0);
                let t0 = step_x(6, rest);
                let treble = step_x(7, t0);

                let r_off = ch * EFFECTS;
                ranges[r_off] = bass;
                ranges[r_off + 1] = voice;
                ranges[r_off + 2] = treble;
                bass_peak = bass_peak.max(bass.abs());
                voice_peak = voice_peak.max(voice.abs());
                treble_peak = treble_peak.max(treble.abs());
            }

            let bass_gain = compressor_gain(bass_peak, &comp_params[0..6], &mut comp_state[0..2]);
            let voice_gain = compressor_gain(voice_peak, &comp_params[6..12], &mut comp_state[2..4]);
            let treble_gain =
                compressor_gain(treble_peak, &comp_params[12..18], &mut comp_state[4..6]);
            for ch in 0..channels {
                let r_off = ch * EFFECTS;
                samples[start + ch] = ranges[r_off] * bass_gain
                    + ranges[r_off + 1] * voice_gain
                    + ranges[r_off + 2] * treble_gain;
            }
        }

        if limit {
            let mut peak = 0.0f32;
            for ch in 0..channels {
                peak = peak.max(samples[start + ch].abs());
            }
            limiter_gain = 1.0 - (1.0 - limiter_gain) * limiter_release;
            if peak * limiter_gain > limiter_ceiling {
                limiter_gain = limiter_ceiling / peak;
            }
            for ch in 0..channels {
                samples[start + ch] *= limiter_gain;
            }
        }
    }

    if limit {
        limiter_state[0] = limiter_gain;
    }
    flush_biquad_states(band_state);
    if compress {
        flush_biquad_states(crossover_state);
    }
    true
}

/// Converts little-endian signed 16-bit PCM bytes into normalized [-1.0, 1.0] floats.
pub fn pcm16_to_float(input: &[u8], out: &mut [f32]) -> bool {
    let sample_count = input.len() / 2;
    if out.len() < sample_count {
        return false;
    }
    const SCALE: f32 = 1.0 / 32768.0;
    let mut i = 0usize;

    #[cfg(target_arch = "aarch64")]
    {
        // SAFETY: Chunk bounds guarantee 8 bytes (4 i16) read and 4 f32 write per iteration.
        unsafe {
            let in_ptr = input.as_ptr();
            let out_ptr = out.as_mut_ptr();
            while i + 4 <= sample_count {
                let v16 = vld1_s16(in_ptr.add(i * 2) as *const i16);
                let v32 = vmovl_s16(v16);
                let vf = vmulq_n_f32(vcvtq_f32_s32(v32), SCALE);
                vst1q_f32(out_ptr.add(i), vf);
                i += 4;
            }
        }
    }

    while i < sample_count {
        let lo = input[i * 2] as u16;
        let hi = input[i * 2 + 1] as u16;
        let sample = (lo | (hi << 8)) as i16;
        out[i] = (sample as f32) * SCALE;
        i += 1;
    }
    true
}

/// Mixes interleaved stereo speech frames from [src] into [dst] with channel gains.
pub fn mix_speech(
    src: &[f32],
    src_frame_offset: usize,
    dst: &mut [f32],
    dst_frame_offset: usize,
    frames: usize,
    left: f32,
    right: f32,
) -> bool {
    let src_start = src_frame_offset.saturating_mul(2);
    let dst_start = dst_frame_offset.saturating_mul(2);
    let samples = frames.saturating_mul(2);
    if src_start.saturating_add(samples) > src.len()
        || dst_start.saturating_add(samples) > dst.len()
    {
        return false;
    }

    let s = &src[src_start..src_start + samples];
    let d = &mut dst[dst_start..dst_start + samples];
    let mut i = 0usize;

    #[cfg(target_arch = "aarch64")]
    {
        let gains = [left, right, left, right];
        // SAFETY: Both slices have length [samples] and loop checks i + 4 <= samples.
        unsafe {
            let vg = vld1q_f32(gains.as_ptr());
            let sp = s.as_ptr();
            let dp = d.as_mut_ptr();
            while i + 4 <= samples {
                let vs = vld1q_f32(sp.add(i));
                let vd = vld1q_f32(dp.add(i));
                vst1q_f32(dp.add(i), vfmaq_f32(vd, vs, vg));
                i += 4;
            }
        }
    }

    while i + 1 < samples {
        d[i] += s[i] * left;
        d[i + 1] += s[i + 1] * right;
        i += 2;
    }
    true
}

/// Mixes a mono or stereo clip into interleaved stereo [dst] using linear interpolation.
#[allow(clippy::too_many_arguments)]
pub fn mix_clip(
    clip_frames: &[f32],
    channels: usize,
    start_pos: f64,
    step: f64,
    left: f32,
    right: f32,
    dst: &mut [f32],
    burst_frames: usize,
) -> Option<f64> {
    if (channels != 1 && channels != 2)
        || !start_pos.is_finite()
        || !step.is_finite()
        || start_pos < 0.0
        || step <= 0.0
        || dst.len() < burst_frames.saturating_mul(2)
    {
        return None;
    }
    let total = clip_frames.len() / channels;
    if total == 0 {
        return Some(start_pos);
    }
    let right_off = channels - 1;
    let mut position = start_pos;

    for i in 0..burst_frames {
        let index = position as usize;
        if index >= total {
            break;
        }
        let next = if index + 1 < total { index + 1 } else { total - 1 };
        let fraction = (position - index as f64) as f32;
        let inv = 1.0 - fraction;
        let at = index * channels;
        let after = next * channels;
        dst[i * 2] += (clip_frames[at] * inv + clip_frames[after] * fraction) * left;
        dst[i * 2 + 1] +=
            (clip_frames[at + right_off] * inv + clip_frames[after + right_off] * fraction) * right;
        position += step;
    }
    Some(position)
}

/// Replaces NaN samples with 0.0 and clamps all samples to [-1.0, 1.0] in place.
pub fn sanitize_and_clamp(buf: &mut [f32]) {
    let mut i = 0usize;

    #[cfg(target_arch = "aarch64")]
    {
        // SAFETY: Loop verifies i + 4 <= buf.len() before NEON vector loads and stores.
        unsafe {
            let vmin = vdupq_n_f32(-1.0);
            let vmax = vdupq_n_f32(1.0);
            let ptr = buf.as_mut_ptr();
            while i + 4 <= buf.len() {
                let v = vld1q_f32(ptr.add(i));
                // Self-equality masks out NaN lanes to 0 before clamping.
                let valid = vceqq_f32(v, v);
                let clean = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(v), valid));
                let clamped = vminq_f32(vmaxq_f32(clean, vmin), vmax);
                vst1q_f32(ptr.add(i), clamped);
                i += 4;
            }
        }
    }

    while i < buf.len() {
        let v = buf[i];
        buf[i] = if v.is_nan() { 0.0 } else { v.clamp(-1.0, 1.0) };
        i += 1;
    }
}

/// Convolves a mono input signal with left and right HRTF impulse responses into interleaved stereo,
/// clamping each output sample to [-1.0, 1.0].
pub fn convolve_hrtf_stereo(
    mono: &[f32],
    left_ir: &[f32],
    right_ir: &[f32],
    out_stereo: &mut [f32],
) -> bool {
    let taps = left_ir.len();
    if taps == 0 || right_ir.len() != taps {
        return false;
    }
    let Some(frames) = mono.len().checked_add(taps - 1) else {
        return false;
    };
    let Some(needed) = frames.checked_mul(2) else {
        return false;
    };
    if out_stereo.len() < needed {
        return false;
    }
    if mono.is_empty() {
        out_stereo[..needed].fill(0.0);
        return true;
    }

    let mono_len = mono.len();
    for n in 0..frames {
        let first = (n + 1).saturating_sub(mono_len);
        let last = n.min(taps - 1);
        let mut l = 0.0f32;
        let mut r = 0.0f32;
        // Slice bounds are guaranteed: first <= t <= last < taps and 0 <= n - t < mono_len.
        for t in first..=last {
            let s = mono[n - t];
            l += s * left_ir[t];
            r += s * right_ir[t];
        }
        out_stereo[2 * n] = if l.is_nan() { 0.0 } else { l.clamp(-1.0, 1.0) };
        out_stereo[2 * n + 1] = if r.is_nan() { 0.0 } else { r.clamp(-1.0, 1.0) };
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    fn identity_kernel() -> Vec<f32> {
        let mut flat = vec![0.0f32; PHASES * TAPS];
        for p in 0..PHASES {
            flat[p * TAPS + (HALF_TAPS - 1)] = 1.0;
        }
        flat
    }

    #[test]
    fn sinc_mono_and_stereo_identity() {
        let kernel = identity_kernel();
        let mut mono_in = vec![0.0f32; 96];
        for (i, v) in mono_in.iter_mut().enumerate() {
            *v = (i as f32) * 0.01;
        }
        let mut mono_out = vec![0.0f32; 32];
        assert!(render_sinc(&mono_in, 96, 1, 24_000, 48_000, 0, 0, &kernel, &mut mono_out, 32));
        for f in 0..32 {
            let expected = mono_in[HALF_TAPS + (f / 2)];
            assert!((mono_out[f] - expected).abs() < 1e-6);
        }

        let mut stereo_in = vec![0.0f32; 96 * 2];
        for i in 0..96 {
            stereo_in[i * 2] = i as f32 * 0.01;
            stereo_in[i * 2 + 1] = -(i as f32) * 0.02;
        }
        let mut stereo_out = vec![0.0f32; 32 * 2];
        assert!(render_sinc(
            &stereo_in,
            96,
            2,
            24_000,
            48_000,
            0,
            0,
            &kernel,
            &mut stereo_out,
            32
        ));
        for f in 0..32 {
            let idx = HALF_TAPS + (f / 2);
            assert!((stereo_out[f * 2] - stereo_in[idx * 2]).abs() < 1e-6);
            assert!((stereo_out[f * 2 + 1] - stereo_in[idx * 2 + 1]).abs() < 1e-6);
        }
    }

    #[test]
    fn sinc_rejects_out_of_bounds_safely() {
        let kernel = identity_kernel();
        let input = vec![0.0f32; 20];
        let mut out = vec![0.0f32; 10];
        assert!(!render_sinc(&input, 20, 1, 48_000, 48_000, 0, 0, &kernel, &mut out, 10));
    }

    #[test]
    fn pcm16_conversion_matches_expected_scale() {
        let bytes: [u8; 10] = [
            0x00, 0x00, // 0
            0x00, 0x80, // -32768 -> -1.0
            0xFF, 0x7F, // 32767
            0x00, 0x40, // 16384 -> 0.5
            0x00, 0xC0, // -16384 -> -0.5
        ];
        let mut out = [0.0f32; 5];
        assert!(pcm16_to_float(&bytes, &mut out));
        assert_eq!(out[0], 0.0);
        assert_eq!(out[1], -1.0);
        assert!((out[2] - (32767.0 / 32768.0)).abs() < 1e-6);
        assert_eq!(out[3], 0.5);
        assert_eq!(out[4], -0.5);
    }

    #[test]
    fn equalizer_biquad_and_limiter_preserve_bounds() {
        let mut samples = [0.5f32, -0.5, 2.0, -2.0, 0.25, -0.25];
        // Passthrough biquad: b0=1, b1=0, b2=0, a1=0, a2=0.
        let band_coeffs = [1.0f32, 0.0, 0.0, 0.0, 0.0];
        let mut band_state = [0.0f32; 8];
        let mut limiter_state = [1.0f32];
        assert!(process_equalizer(
            &mut samples,
            2,
            &band_coeffs,
            &mut band_state,
            false,
            &[],
            &mut [],
            &[],
            &mut [],
            true,
            0.99,
            0.95,
            &mut limiter_state,
        ));
        for &s in &samples {
            assert!(s.abs() <= 0.9501, "Sample exceeded limiter ceiling: {s}");
        }
    }

    #[test]
    fn mix_and_sanitize_handles_nan_and_clipping() {
        let src = [0.5f32, -0.5, 1.0, -1.0, 0.25, 0.25];
        let mut dst = [0.5f32, 0.5, f32::NAN, -0.5, 0.0, 0.0];
        assert!(mix_speech(&src, 0, &mut dst, 0, 3, 1.0, 1.0));
        sanitize_and_clamp(&mut dst);
        assert_eq!(dst[0], 1.0);
        assert_eq!(dst[1], 0.0);
        assert_eq!(dst[2], 0.0);
        assert_eq!(dst[3], -1.0);
        assert_eq!(dst[4], 0.25);
        assert_eq!(dst[5], 0.25);
    }

    #[test]
    fn mix_clip_advances_position_and_interpolates() {
        let clip = [0.0f32, 1.0, 0.0];
        let mut dst = [0.0f32; 8];
        let next = mix_clip(&clip, 1, 0.0, 0.5, 0.5, 1.0, &mut dst, 4).unwrap();
        assert!((next - 2.0).abs() < 1e-9);
        assert!((dst[0] - 0.0).abs() < 1e-6);
        assert!((dst[2] - 0.25).abs() < 1e-6);
        assert!((dst[3] - 0.5).abs() < 1e-6);
        assert!((dst[4] - 0.5).abs() < 1e-6);
        assert!((dst[5] - 1.0).abs() < 1e-6);
    }

    #[test]
    fn hrtf_stereo_impulse_and_clamping() {
        let mono = [0.5f32];
        let left_ir = [0.2f32, -0.4, 3.0];
        let right_ir = [0.8f32, 0.1, -3.0];
        let mut out = [0.0f32; 6];
        assert!(convolve_hrtf_stereo(&mono, &left_ir, &right_ir, &mut out));
        assert!((out[0] - 0.1).abs() < 1e-6);
        assert!((out[1] - 0.4).abs() < 1e-6);
        assert!((out[2] - (-0.2)).abs() < 1e-6);
        assert!((out[3] - 0.05).abs() < 1e-6);
        assert_eq!(out[4], 1.0);
        assert_eq!(out[5], -1.0);
    }

    #[test]
    fn hrtf_stereo_rejects_invalid_inputs() {
        let mut out = [0.0f32; 4];
        assert!(!convolve_hrtf_stereo(&[1.0], &[], &[], &mut out));
        assert!(!convolve_hrtf_stereo(&[1.0], &[1.0, 2.0], &[1.0], &mut out));
        assert!(!convolve_hrtf_stereo(&[1.0], &[1.0, 2.0], &[1.0, 2.0], &mut out[..2]));
    }
}
