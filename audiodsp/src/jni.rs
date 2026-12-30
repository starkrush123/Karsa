//! Zero-dependency raw JNI bindings with panic firewalls for Karsa audio DSP.

use core::ffi::c_void;
use core::slice;
use std::panic::{catch_unwind, AssertUnwindSafe};

use crate::dsp;
use crate::sonic;

type JBoolean = u8;
type JByte = i8;
type JInt = i32;
type JLong = i64;
type JFloat = f32;
type JDouble = f64;
type JSize = i32;
type JObject = *mut c_void;
type JClass = JObject;
type JArray = JObject;
type JByteArray = JArray;
type JFloatArray = JArray;
type JniEnv = *const *const *const c_void;

const JNI_FALSE: JBoolean = 0;
const JNI_TRUE: JBoolean = 1;
const JNI_COMMIT_AND_FREE: JInt = 0;
const JNI_ABORT: JInt = 2;

// Verified JNINativeInterface vtable indices in JDK 17 and Android NDK 27.3 jni.h.
const IDX_GET_ARRAY_LENGTH: usize = 171;
const IDX_GET_BYTE_ARRAY_ELEMENTS: usize = 184;
const IDX_GET_FLOAT_ARRAY_ELEMENTS: usize = 189;
const IDX_RELEASE_BYTE_ARRAY_ELEMENTS: usize = 192;
const IDX_RELEASE_FLOAT_ARRAY_ELEMENTS: usize = 197;

type GetArrayLengthFn = unsafe extern "system" fn(JniEnv, JArray) -> JSize;
type GetByteArrayElementsFn =
    unsafe extern "system" fn(JniEnv, JByteArray, *mut JBoolean) -> *mut JByte;
type GetFloatArrayElementsFn =
    unsafe extern "system" fn(JniEnv, JFloatArray, *mut JBoolean) -> *mut JFloat;
type ReleaseByteArrayElementsFn =
    unsafe extern "system" fn(JniEnv, JByteArray, *mut JByte, JInt);
type ReleaseFloatArrayElementsFn =
    unsafe extern "system" fn(JniEnv, JFloatArray, *mut JFloat, JInt);

#[inline]
unsafe fn vtable_entry(env: JniEnv, index: usize) -> *const c_void {
    *(*env).add(index)
}

unsafe fn array_len(env: JniEnv, array: JArray) -> Option<usize> {
    if env.is_null() || array.is_null() {
        return None;
    }
    let f: GetArrayLengthFn = core::mem::transmute(vtable_entry(env, IDX_GET_ARRAY_LENGTH));
    let len = f(env, array);
    if len < 0 {
        None
    } else {
        Some(len as usize)
    }
}

struct FloatArrayGuard {
    env: JniEnv,
    array: JFloatArray,
    ptr: *mut f32,
    len: usize,
    commit: bool,
}

impl FloatArrayGuard {
    unsafe fn acquire(env: JniEnv, array: JFloatArray, writable: bool) -> Option<Self> {
        let len = array_len(env, array)?;
        if len == 0 {
            return Some(Self {
                env,
                array,
                ptr: core::ptr::NonNull::dangling().as_ptr(),
                len: 0,
                commit: false,
            });
        }
        let f: GetFloatArrayElementsFn =
            core::mem::transmute(vtable_entry(env, IDX_GET_FLOAT_ARRAY_ELEMENTS));
        let ptr = f(env, array, core::ptr::null_mut());
        if ptr.is_null() {
            return None;
        }
        Some(Self {
            env,
            array,
            ptr,
            len,
            commit: writable,
        })
    }

    fn as_slice(&self) -> &[f32] {
        if self.len == 0 {
            &[]
        } else {
            unsafe { slice::from_raw_parts(self.ptr, self.len) }
        }
    }

    fn as_mut_slice(&mut self) -> &mut [f32] {
        if self.len == 0 {
            &mut []
        } else {
            unsafe { slice::from_raw_parts_mut(self.ptr, self.len) }
        }
    }

    fn abort(&mut self) {
        self.commit = false;
    }
}

impl Drop for FloatArrayGuard {
    fn drop(&mut self) {
        if self.len == 0 {
            return;
        }
        unsafe {
            let f: ReleaseFloatArrayElementsFn =
                core::mem::transmute(vtable_entry(self.env, IDX_RELEASE_FLOAT_ARRAY_ELEMENTS));
            let mode = if self.commit { JNI_COMMIT_AND_FREE } else { JNI_ABORT };
            f(self.env, self.array, self.ptr, mode);
        }
    }
}

struct ByteArrayGuard {
    env: JniEnv,
    array: JByteArray,
    ptr: *mut JByte,
    len: usize,
}

impl ByteArrayGuard {
    unsafe fn acquire_read(env: JniEnv, array: JByteArray) -> Option<Self> {
        let len = array_len(env, array)?;
        if len == 0 {
            return Some(Self {
                env,
                array,
                ptr: core::ptr::NonNull::dangling().as_ptr(),
                len: 0,
            });
        }
        let f: GetByteArrayElementsFn =
            core::mem::transmute(vtable_entry(env, IDX_GET_BYTE_ARRAY_ELEMENTS));
        let ptr = f(env, array, core::ptr::null_mut());
        if ptr.is_null() {
            return None;
        }
        Some(Self {
            env,
            array,
            ptr,
            len,
        })
    }

    fn as_u8_slice(&self) -> &[u8] {
        if self.len == 0 {
            &[]
        } else {
            unsafe { slice::from_raw_parts(self.ptr as *const u8, self.len) }
        }
    }
}

impl Drop for ByteArrayGuard {
    fn drop(&mut self) {
        if self.len == 0 {
            return;
        }
        unsafe {
            let f: ReleaseByteArrayElementsFn =
                core::mem::transmute(vtable_entry(self.env, IDX_RELEASE_BYTE_ARRAY_ELEMENTS));
            f(self.env, self.array, self.ptr, JNI_ABORT);
        }
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_renderSinc(
    env: JniEnv,
    _class: JClass,
    input: JFloatArray,
    buffer_frames: JInt,
    channels: JInt,
    in_rate: JInt,
    out_rate: JInt,
    dropped: JLong,
    start_out_index: JLong,
    kernel_flat: JFloatArray,
    out: JFloatArray,
    out_frames: JInt,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        if buffer_frames < 0 || channels <= 0 || out_frames < 0 {
            return false;
        }
        let Some(input_guard) = FloatArrayGuard::acquire(env, input, false) else {
            return false;
        };
        let Some(kernel_guard) = FloatArrayGuard::acquire(env, kernel_flat, false) else {
            return false;
        };
        let Some(mut out_guard) = FloatArrayGuard::acquire(env, out, true) else {
            return false;
        };
        let success = dsp::render_sinc(
            input_guard.as_slice(),
            buffer_frames as usize,
            channels as usize,
            in_rate as i64,
            out_rate as i64,
            dropped,
            start_out_index,
            kernel_guard.as_slice(),
            out_guard.as_mut_slice(),
            out_frames as usize,
        );
        if !success {
            out_guard.abort();
        }
        success
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_processEqualizer(
    env: JniEnv,
    _class: JClass,
    samples: JFloatArray,
    channels: JInt,
    band_coeffs: JFloatArray,
    band_state: JFloatArray,
    compress: JBoolean,
    crossover_coeffs: JFloatArray,
    crossover_state: JFloatArray,
    comp_params: JFloatArray,
    comp_state: JFloatArray,
    limit: JBoolean,
    limiter_release: JFloat,
    limiter_ceiling: JFloat,
    limiter_state: JFloatArray,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        if channels <= 0 {
            return false;
        }
        let Some(mut samples_guard) = FloatArrayGuard::acquire(env, samples, true) else {
            return false;
        };
        let Some(band_coeffs_guard) = FloatArrayGuard::acquire(env, band_coeffs, false) else {
            return false;
        };
        let Some(mut band_state_guard) = FloatArrayGuard::acquire(env, band_state, true) else {
            return false;
        };
        let Some(xover_coeffs_guard) = FloatArrayGuard::acquire(env, crossover_coeffs, false)
        else {
            return false;
        };
        let Some(mut xover_state_guard) = FloatArrayGuard::acquire(env, crossover_state, true)
        else {
            return false;
        };
        let Some(comp_params_guard) = FloatArrayGuard::acquire(env, comp_params, false) else {
            return false;
        };
        let Some(mut comp_state_guard) = FloatArrayGuard::acquire(env, comp_state, true) else {
            return false;
        };
        let Some(mut limiter_state_guard) = FloatArrayGuard::acquire(env, limiter_state, true)
        else {
            return false;
        };

        let success = dsp::process_equalizer(
            samples_guard.as_mut_slice(),
            channels as usize,
            band_coeffs_guard.as_slice(),
            band_state_guard.as_mut_slice(),
            compress != JNI_FALSE,
            xover_coeffs_guard.as_slice(),
            xover_state_guard.as_mut_slice(),
            comp_params_guard.as_slice(),
            comp_state_guard.as_mut_slice(),
            limit != JNI_FALSE,
            limiter_release,
            limiter_ceiling,
            limiter_state_guard.as_mut_slice(),
        );
        if !success {
            samples_guard.abort();
            band_state_guard.abort();
            xover_state_guard.abort();
            comp_state_guard.abort();
            limiter_state_guard.abort();
        }
        success
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_pcm16ToFloat(
    env: JniEnv,
    _class: JClass,
    input: JByteArray,
    out: JFloatArray,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(in_guard) = ByteArrayGuard::acquire_read(env, input) else {
            return false;
        };
        let Some(mut out_guard) = FloatArrayGuard::acquire(env, out, true) else {
            return false;
        };
        let success = dsp::pcm16_to_float(in_guard.as_u8_slice(), out_guard.as_mut_slice());
        if !success {
            out_guard.abort();
        }
        success
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_mixSpeech(
    env: JniEnv,
    _class: JClass,
    src: JFloatArray,
    src_frame_offset: JInt,
    dst: JFloatArray,
    dst_frame_offset: JInt,
    frames: JInt,
    left: JFloat,
    right: JFloat,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        if src_frame_offset < 0 || dst_frame_offset < 0 || frames < 0 {
            return false;
        }
        let Some(src_guard) = FloatArrayGuard::acquire(env, src, false) else {
            return false;
        };
        let Some(mut dst_guard) = FloatArrayGuard::acquire(env, dst, true) else {
            return false;
        };
        let success = dsp::mix_speech(
            src_guard.as_slice(),
            src_frame_offset as usize,
            dst_guard.as_mut_slice(),
            dst_frame_offset as usize,
            frames as usize,
            left,
            right,
        );
        if !success {
            dst_guard.abort();
        }
        success
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_mixClip(
    env: JniEnv,
    _class: JClass,
    clip_frames: JFloatArray,
    channels: JInt,
    start_pos: JDouble,
    step: JDouble,
    left: JFloat,
    right: JFloat,
    dst: JFloatArray,
    burst_frames: JInt,
) -> JDouble {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        if channels <= 0 || burst_frames < 0 {
            return f64::NAN;
        }
        let Some(clip_guard) = FloatArrayGuard::acquire(env, clip_frames, false) else {
            return f64::NAN;
        };
        let Some(mut dst_guard) = FloatArrayGuard::acquire(env, dst, true) else {
            return f64::NAN;
        };
        match dsp::mix_clip(
            clip_guard.as_slice(),
            channels as usize,
            start_pos,
            step,
            left,
            right,
            dst_guard.as_mut_slice(),
            burst_frames as usize,
        ) {
            Some(pos) => pos,
            None => {
                dst_guard.abort();
                f64::NAN
            }
        }
    }));
    result.unwrap_or(f64::NAN)
}

#[no_mangle]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_sanitizeAndClamp(
    env: JniEnv,
    _class: JClass,
    buf: JFloatArray,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(mut buf_guard) = FloatArrayGuard::acquire(env, buf, true) else {
            return false;
        };
        dsp::sanitize_and_clamp(buf_guard.as_mut_slice());
        true
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_sonicSpeedUp(
    env: JniEnv,
    _class: JClass,
    input: JFloatArray,
    input_frames: JInt,
    channels: JInt,
    sample_rate: JInt,
    speed: JFloat,
    state: JFloatArray,
    out: JFloatArray,
) -> JLong {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        if input_frames < 0 || channels <= 0 || sample_rate <= 0 {
            return -1;
        }
        let Some(input_guard) = FloatArrayGuard::acquire(env, input, false) else {
            return -1;
        };
        let Some(mut state_guard) = FloatArrayGuard::acquire(env, state, true) else {
            return -1;
        };
        let Some(mut out_guard) = FloatArrayGuard::acquire(env, out, true) else {
            return -1;
        };
        match sonic::speed_up(
            input_guard.as_slice(),
            input_frames as usize,
            channels as usize,
            sample_rate as usize,
            speed,
            state_guard.as_mut_slice(),
            out_guard.as_mut_slice(),
        ) {
            Some((consumed, written))
                if consumed <= i32::MAX as usize && written <= i32::MAX as usize =>
            {
                ((consumed as i64) << 32) | (written as i64)
            }
            _ => {
                state_guard.abort();
                out_guard.abort();
                -1
            }
        }
    }));
    result.unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_google_android_accessibility_utils_output_NativeAudioDsp_renderHrtfStereo(
    env: JniEnv,
    _class: JClass,
    mono: JFloatArray,
    left_ir: JFloatArray,
    right_ir: JFloatArray,
    out_stereo: JFloatArray,
) -> JBoolean {
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(mono_guard) = FloatArrayGuard::acquire(env, mono, false) else {
            return false;
        };
        let Some(left_guard) = FloatArrayGuard::acquire(env, left_ir, false) else {
            return false;
        };
        let Some(right_guard) = FloatArrayGuard::acquire(env, right_ir, false) else {
            return false;
        };
        let Some(mut out_guard) = FloatArrayGuard::acquire(env, out_stereo, true) else {
            return false;
        };
        let success = dsp::convolve_hrtf_stereo(
            mono_guard.as_slice(),
            left_guard.as_slice(),
            right_guard.as_slice(),
            out_guard.as_mut_slice(),
        );
        if !success {
            out_guard.abort();
        }
        success
    }));
    if ok.unwrap_or(false) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
