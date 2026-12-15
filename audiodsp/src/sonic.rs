//! Pitch-preserving speech speedup based on Bill Cox's Sonic algorithm (Apache 2.0).

const MIN_PITCH_HZ: usize = 65;
const MAX_PITCH_HZ: usize = 400;
const AMDF_FREQ_HZ: usize = 4000;
const MIN_SAMPLE_RATE: usize = 4_000;
const MAX_SAMPLE_RATE: usize = 192_000;
const MAX_CHANNELS: usize = 8;
const MAX_SPEED: f32 = 6.0;

/// Speeds up interleaved PCM frames without shifting pitch.
///
/// Updates `state` (`[prev_period, prev_min_diff, time_error]`) in place and returns
/// `(consumed_frames, written_frames)` on success.
#[allow(clippy::too_many_arguments)]
pub fn speed_up(
    input: &[f32],
    input_frames: usize,
    channels: usize,
    sample_rate: usize,
    speed: f32,
    state: &mut [f32],
    out: &mut [f32],
) -> Option<(usize, usize)> {
    if channels == 0
        || channels > MAX_CHANNELS
        || !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate)
        || !speed.is_finite()
        || speed < 1.0
        || speed > MAX_SPEED
        || state.len() < 3
    {
        return None;
    }
    let input_samples = input_frames.checked_mul(channels)?;
    if input.len() < input_samples || out.len() < input_samples {
        return None;
    }
    if input_frames == 0 {
        return Some((0, 0));
    }
    if speed <= 1.0001 {
        out[..input_samples].copy_from_slice(&input[..input_samples]);
        return Some((input_frames, input_frames));
    }

    let min_period = (sample_rate / MAX_PITCH_HZ).max(1);
    let max_period = (sample_rate / MIN_PITCH_HZ).max(min_period + 1);
    let max_required = max_period * 2;
    if input_frames < max_required {
        return Some((0, 0));
    }

    let skip = if sample_rate > AMDF_FREQ_HZ {
        sample_rate / AMDF_FREQ_HZ
    } else {
        1
    };

    let mut prev_period = if state[0].is_finite() && state[0] >= 0.0 {
        state[0] as usize
    } else {
        0
    };
    let mut prev_min_diff = if state[1].is_finite() && state[1] >= 0.0 {
        state[1]
    } else {
        0.0
    };
    let mut time_error = if state[2].is_finite() { state[2] } else { 0.0 };

    // Reuse one scratch buffer across pitch searches in this chunk.
    let mut down = if channels > 1 || skip > 1 {
        vec![0.0f32; max_required]
    } else {
        Vec::new()
    };

    let out_cap = out.len() / channels;
    let mut position = 0usize;
    let mut written = 0usize;

    while position + max_required <= input_frames {
        if speed < 2.0 && time_error < 0.0 {
            let available = input_frames - position;
            let needed = (1.0 - time_error * speed / (speed - 1.0)).max(0.0) as usize;
            let count = needed.min(available).min(out_cap - written);
            if count > 0 {
                let src_start = position * channels;
                let dst_start = written * channels;
                let n = count * channels;
                out[dst_start..dst_start + n].copy_from_slice(&input[src_start..src_start + n]);
                position += count;
                written += count;
                time_error += (count as f32) * (speed - 1.0) / speed;
            } else {
                // Zero-length copy can happen if floating-point drift leaves time_error near -0.
                time_error = 0.0;
            }
            continue;
        }

        let period = find_pitch_period(
            &input[position * channels..],
            channels,
            min_period,
            max_period,
            max_required,
            skip,
            &mut down,
            &mut prev_period,
            &mut prev_min_diff,
        );

        let new_samples = if speed >= 2.0 {
            ((period as f32) / (speed - 1.0)).round() as usize
        } else {
            period
        }
        .clamp(1, period);

        if written + new_samples > out_cap {
            break;
        }

        overlap_add(
            new_samples,
            channels,
            &mut out[written * channels..],
            &input[position * channels..],
            &input[(position + period) * channels..],
        );
        written += new_samples;
        position += period + new_samples;

        if speed < 2.0 {
            time_error += (new_samples as f32) - ((period + new_samples) as f32) / speed;
        }
    }

    state[0] = prev_period as f32;
    state[1] = prev_min_diff;
    state[2] = time_error;
    Some((position, written))
}

#[allow(clippy::too_many_arguments)]
fn find_pitch_period(
    samples: &[f32],
    channels: usize,
    min_period: usize,
    max_period: usize,
    max_required: usize,
    skip: usize,
    down: &mut [f32],
    prev_period: &mut usize,
    prev_min_diff: &mut f32,
) -> usize {
    let (period, min_diff, max_diff) = if channels == 1 && skip == 1 {
        find_pitch_period_in_range(samples, min_period, max_period)
    } else {
        let down_len = max_required / skip;
        down_sample_input(samples, channels, skip, down_len, down);
        let ds_min = (min_period / skip).max(1);
        let ds_max = (max_period / skip).min(down_len / 2).max(ds_min);
        let (mut p, mut min_d, mut max_d) = find_pitch_period_in_range(&down[..down_len], ds_min, ds_max);
        if skip > 1 {
            p *= skip;
            let lo = p.saturating_sub(skip << 2).max(min_period);
            let hi = (p + (skip << 2)).min(max_period);
            if channels == 1 {
                (p, min_d, max_d) = find_pitch_period_in_range(samples, lo, hi);
            } else {
                down_sample_input(samples, channels, 1, max_required, down);
                (p, min_d, max_d) = find_pitch_period_in_range(&down[..max_required], lo, hi);
            }
        }
        (p, min_d, max_d)
    };

    let ret = if prev_period_better(*prev_period, *prev_min_diff, min_diff, max_diff) {
        (*prev_period).clamp(min_period, max_period)
    } else {
        period
    };
    *prev_min_diff = min_diff;
    *prev_period = period;
    ret
}

fn down_sample_input(
    samples: &[f32],
    channels: usize,
    skip: usize,
    down_len: usize,
    out: &mut [f32],
) {
    let group = channels * skip;
    let inv = 1.0f32 / (group as f32);
    for (i, dst) in out.iter_mut().take(down_len).enumerate() {
        let base = i * group;
        let mut sum = 0.0f32;
        for j in 0..group {
            sum += samples[base + j];
        }
        *dst = sum * inv;
    }
}

fn find_pitch_period_in_range(
    samples: &[f32],
    min_period: usize,
    max_period: usize,
) -> (usize, f32, f32) {
    let mut best_period = min_period;
    let mut min_diff = f32::INFINITY;
    let mut max_diff = 0.0f32;
    let clamped_max = max_period.min(samples.len() / 2);

    for period in min_period..=clamped_max {
        let mut diff = 0.0f32;
        for i in 0..period {
            diff += (samples[i] - samples[i + period]).abs();
        }
        let mean = diff / (period as f32);
        if mean < min_diff {
            min_diff = mean;
            best_period = period;
        }
        if mean > max_diff {
            max_diff = mean;
        }
    }

    if !min_diff.is_finite() {
        min_diff = 0.0;
    }
    (best_period, min_diff, max_diff)
}

#[inline]
fn prev_period_better(prev_period: usize, prev_min_diff: f32, min_diff: f32, max_diff: f32) -> bool {
    if min_diff == 0.0 || prev_period == 0 {
        return false;
    }
    if max_diff > min_diff * 3.0 {
        return false;
    }
    if min_diff * 2.0 <= prev_min_diff * 3.0 {
        return false;
    }
    true
}

#[inline]
fn overlap_add(
    num_samples: usize,
    channels: usize,
    out: &mut [f32],
    ramp_down: &[f32],
    ramp_up: &[f32],
) {
    let inv = 1.0f32 / (num_samples as f32);
    for t in 0..num_samples {
        let up = (t as f32) * inv;
        let down = 1.0 - up;
        let base = t * channels;
        for c in 0..channels {
            out[base + c] = ramp_down[base + c] * down + ramp_up[base + c] * up;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::f32::consts::TAU;

    fn sine_wave(sample_rate: usize, freq_hz: f32, frames: usize, channels: usize) -> Vec<f32> {
        let mut out = vec![0.0f32; frames * channels];
        for i in 0..frames {
            let s = (TAU * freq_hz * (i as f32) / (sample_rate as f32)).sin() * 0.8;
            for c in 0..channels {
                out[i * channels + c] = if c == 0 { s } else { -s * 0.5 };
            }
        }
        out
    }

    fn estimate_frequency(samples: &[f32], sample_rate: usize) -> f32 {
        // Count rising zero-crossings to verify pitch stays close to the source tone.
        let mut crossings = 0usize;
        let mut first = None;
        let mut last = 0usize;
        for i in 1..samples.len() {
            if samples[i - 1] <= 0.0 && samples[i] > 0.0 {
                if first.is_none() {
                    first = Some(i);
                }
                last = i;
                crossings += 1;
            }
        }
        let start = first.unwrap_or(0);
        if crossings < 2 || last <= start {
            return 0.0;
        }
        ((crossings - 1) as f32) * (sample_rate as f32) / ((last - start) as f32)
    }

    #[test]
    fn speed_up_scales_duration_and_preserves_pitch() {
        let sr = 24_000;
        let frames = sr; // 1 second
        let input = sine_wave(sr, 180.0, frames, 1);

        for &speed in &[1.25f32, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0, 5.0, 6.0] {
            let mut state = [0.0f32; 3];
            let mut out = vec![0.0f32; input.len()];
            let (consumed, written) = speed_up(&input, frames, 1, sr, speed, &mut state, &mut out)
                .expect("speed_up should succeed");
            assert!(consumed > frames / 2);
            let actual_ratio = (consumed as f32) / (written as f32);
            assert!(
                (actual_ratio - speed).abs() / speed < 0.08,
                "speed {speed}: ratio {actual_ratio}"
            );
            let freq = estimate_frequency(&out[..written], sr);
            assert!(
                (freq - 180.0).abs() < 12.0,
                "speed {speed}: pitch drifted to {freq} Hz"
            );
        }
    }

    #[test]
    fn speed_up_handles_stereo_and_silence() {
        let sr = 16_000;
        let frames = 8_000;
        let stereo = sine_wave(sr, 220.0, frames, 2);
        let mut state = [0.0f32; 3];
        let mut out = vec![0.0f32; stereo.len()];
        let (consumed, written) =
            speed_up(&stereo, frames, 2, sr, 2.5, &mut state, &mut out).unwrap();
        assert!(consumed > 0 && written > 0);
        assert!(out[..written * 2].iter().all(|v| v.is_finite() && v.abs() <= 1.0));

        let silence = vec![0.0f32; frames];
        let mut s_state = [0.0f32; 3];
        let mut s_out = vec![1.0f32; frames];
        let (sc, sw) = speed_up(&silence, frames, 1, sr, 2.0, &mut s_state, &mut s_out).unwrap();
        assert!(sc > 0 && sw > 0);
        assert!(s_out[..sw].iter().all(|&v| v == 0.0));
    }

    #[test]
    fn speed_up_rejects_invalid_args() {
        let input = vec![0.0f32; 64];
        let mut state = [0.0f32; 3];
        let mut out = vec![0.0f32; 64];
        assert!(speed_up(&input, 64, 0, 24_000, 2.0, &mut state, &mut out).is_none());
        assert!(speed_up(&input, 64, 1, 24_000, 0.5, &mut state, &mut out).is_none());
        assert!(speed_up(&input, 64, 1, 24_000, f32::NAN, &mut state, &mut out).is_none());
        assert!(speed_up(&input, 64, 1, 1_000, 2.0, &mut state, &mut out).is_none());
    }

    #[test]
    fn speed_up_preserves_continuity_across_streaming_chunks() {
        let sr = 24_000;
        let frames = sr;
        let input = sine_wave(sr, 180.0, frames, 1);

        for &speed in &[1.5f32, 2.5, 4.0] {
            let mut state = [0.0f32; 3];
            let mut buf = Vec::new();
            let mut total_written = 0usize;
            let mut out = vec![0.0f32; frames];
            for chunk in input.chunks(512) {
                buf.extend_from_slice(chunk);
                if let Some((consumed, written)) =
                    speed_up(&buf, buf.len(), 1, sr, speed, &mut state, &mut out)
                {
                    if consumed > 0 {
                        buf.drain(..consumed);
                    }
                    total_written += written;
                }
            }
            let consumed_total = frames - buf.len();
            let actual_ratio = (consumed_total as f32) / (total_written as f32);
            assert!(
                (actual_ratio - speed).abs() / speed < 0.08,
                "streaming speed {speed}: ratio {actual_ratio}"
            );
        }
    }
}
