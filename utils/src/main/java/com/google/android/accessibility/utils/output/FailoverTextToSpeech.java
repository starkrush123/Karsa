/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.output;

import static android.speech.tts.TextToSpeech.LANG_AVAILABLE;
import static android.speech.tts.TextToSpeech.LANG_COUNTRY_AVAILABLE;
import static android.speech.tts.TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE;
import static android.speech.tts.TextToSpeech.QUEUE_ADD;
import static androidx.core.content.ContextCompat.RECEIVER_EXPORTED;
import static androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED;
import static com.google.android.accessibility.utils.output.SpeechCacheManager.CACHE_UTTERANCE_ID_PREFIX;
import static java.util.Locale.forLanguageTag;

import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.os.PowerManager.WakeLock;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings.Secure;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeech.Engine;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.telephony.TelephonyManager;
import android.text.Spannable;
import android.text.TextUtils;
import android.text.style.LocaleSpan;
import android.text.style.TtsSpan;
import android.util.Log;
import android.util.Pair;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.utils.AudioModes;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.KeepScreenOn;
import com.google.android.accessibility.utils.Logger;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.ChangeLocaleAction;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.SpannableUtils.IdentifierSpan;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.broadcast.SameThreadBroadcastReceiver;
import com.google.android.accessibility.utils.compat.provider.SettingsCompatUtils.SecureCompatUtils;
import com.google.android.accessibility.utils.compat.speech.tts.TextToSpeechCompatUtils;
import com.google.android.accessibility.utils.output.SpeechCacheManager.LoadSpeechResultNotifier;
import com.google.android.accessibility.utils.output.SpeechCachePlayer.PlaybackStateListener;
import com.google.android.accessibility.utils.output.SpeechCachePlayer.SpeechInfo;
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.auto.value.AutoValue;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Wrapper for {@link TextToSpeech} that handles fail-over when a specific engine does not work.
 *
 * <p>Does <strong>NOT</strong> implement queuing! Every call to {@link #speak} flushes the global
 * speech queue.
 *
 * <p>This wrapper handles the following:
 *
 * <ul>
 *   <li>Fail-over from a failing TTS to a working one
 *   <li>Splitting utterances into &lt;4k character chunks
 *   <li>Switching to the system TTS when media is unmounted
 *   <li>Utterance-specific pitch and rate changes
 *   <li>Pitch and rate changes relative to the user preference
 * </ul>
 */
@SuppressWarnings("deprecation")
public class FailoverTextToSpeech {
  private static final String TAG = "FailoverTextToSpeech";

  /** The package name for the Google TTS engine. */
  private static final String PACKAGE_GOOGLE_TTS = "com.google.android.tts";

  /** Number of times a TTS engine can fail before switching. */
  private static final int MAX_TTS_FAILURES = 3;

  /** Maximum number of TTS error messages to print to the log. */
  private static final int MAX_LOG_MESSAGES = 10;

  public static final String AGGRESSIVE_CHUNK = "AggressiveChunk";

  public static final int VALUE_ON = 1;

  // Some apps have their own rate setting and send the absolute rate
  // Others have rate increase/decrease controls and just send the multiplier
  public static final String RATE_PARAMETER_TYPE = "RateParameterType";
  public static final int MULTIPLIER = 0; // This is the default
  public static final int ABSOLUTE = 1;

  /**
   * Ensure the consecutive manipulation is thread safe. For example, to synthesize file with give
   * locale, we need to invoke {@link TextToSpeech#setLanguage(Locale)} and {@link
   * TextToSpeech#synthesizeToFile(CharSequence, Bundle, File, String)}.
   */
  private final Object ttsLock = new Object();

  private static final long BINDER_CALL_HANG_TIMEOUT_MS = 4_500L;

  /** Executes blocking TextToSpeech Binder IPC calls off the main thread. */
  private final TtsBinderDispatcher binderDispatcher;

  private volatile @Nullable Voice cachedTtsVoice;

  /** Removes the speech from the speech cache with the given {@link SpeechInfo}. */
  void removeSpeech(SpeechInfo speechInfo) {
    if (speechCacheManager != null) {
      speechCacheManager.removeSpeech(speechInfo);
    }
  }

  /** Clears the entire in-memory speech cache. */
  void cleanCache() {
    if (speechCacheManager != null) {
      speechCacheManager.cleanCache();
    }
  }

  /**
   * Sets the voice for the TTS engine.
   *
   * @param voice The voice to set.
   */
  public void setVoice(Voice voice) {
    final TextToSpeech engine = tts;
    if (engine == null || !isReady() || voice == null) {
      return;
    }
    cachedTtsVoice = voice;
    enqueueBinderCommand(
        "setVoice",
        /* isFlush= */ false,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            engine.setVoice(voice);
          } catch (RuntimeException e) {
            LogUtils.w(TAG, "setVoice failed: %s", e);
          }
        });
  }

  public long getCacheSizeMb() {
    if (speechCacheManager != null) {
      return speechCacheManager.getCacheSizeMb();
    }
    return -1;
  }

  /** Class defining constants used for describing speech parameters. */
  public static final class SpeechParam {
    /** Float parameter for controlling speech volume. Range is {0 ... 2}. */
    public static final String VOLUME = Engine.KEY_PARAM_VOLUME;

    /** Float parameter for controlling speech rate. Range is {0 ... 2}. */
    public static final String RATE = "rate";

    /** Float parameter for controlling speech pitch. Range is {0 ... 2}. */
    public static final String PITCH = "pitch";

    public static final String FALLBACK_LOCALE =
        "com.google.android.tts:EnableEnUsVoiceSelectionFallback";

    /** Silence in milliseconds inserted before speaking this fragment. */
    public static final String PAUSE_BEFORE_MS = "pause_before_ms";

    private SpeechParam() {}
  }

  public static final String PREF_ITEM_PAUSE_MS_KEY = "pref_item_pause_ms";
  public static final int ITEM_PAUSE_MS_DEFAULT = 20;
  public static final int ITEM_PAUSE_MS_MIN = 0;
  public static final int ITEM_PAUSE_MS_MAX = 100;
  public static final int ITEM_PAUSE_MS_STEP = 10;
  private static final int MAX_INTERNAL_PAUSE_MS = ITEM_PAUSE_MS_MAX * 2;
  private static final String SILENCE_UTTERANCE_ID_PREFIX = "silence:";

  /**
   * Constant to flush speech globally. The constant corresponds to the non-public API {@link
   * TextToSpeech#QUEUE_DESTROY}. To avoid a bug, we always need to use {@link
   * TextToSpeech#QUEUE_FLUSH} before using {@link #SPEECH_FLUSH_ALL} -- on Android version M only.
   */
  static final int SPEECH_FLUSH_ALL = 2;

  /**
   * What fraction of the volume seekbar corresponds to a doubling of audio volume.
   *
   * <p>During a phone call, TalkBack speech is redirected from STREAM_MUSIC to STREAM_VOICE_CALL,
   * causing an unexpected change in TalkBack speech volume. During a phone call, we reduce the
   * TalkBack speech volume based on the volume difference between STREAM_MUSIC and
   * STREAM_VOICE_CALL. VOLUME_FRAC_PER_DOUBLING controls the amount of volume reduction per
   * difference of STREAM_MUSIC vs STREAM_VOICE_CALL.
   *
   * <p>On nexus 6, volume doubles every 11% volume seekbar step. On samsung s5, volume doubles
   * every 27% volume step. Setting adjustment too aggressively (too low) causes effective volume to
   * go down when call volume is higher -- the call volume seekbar would work in reverse for
   * TalkBack speech. Setting this adjustment too conservatively (too high) causes the original
   * volume jump to continue, though in lesser degree.
   */
  private static final float VOLUME_FRAC_PER_DOUBLING = 0.25f;

  /**
   * {@link BroadcastReceiver} for determining changes in the media state used for switching the TTS
   * engine.
   */
  private final MediaMountStateMonitor mediaStateMonitor = new MediaMountStateMonitor();

  /** A list of installed TTS engines. */
  private final LinkedList<String> installedTtsEngines = new LinkedList<>();

  private final Context context;
  private final ContentResolver resolver;

  /** The TTS engine. */
  private volatile TextToSpeech tts;

  /** The engine loaded into the current TTS. */
  private volatile String ttsEngine;

  public static final String PREF_TTS_ENGINE_KEY = "pref_tts_engine";
  public static final String PREF_USE_ACCESSIBILITY_STREAM_KEY = "pref_use_accessibility_stream";

  /**
   * The volume speech and sounds use: one of the STREAM_ values below. Before it, the switch above
   * chose between the accessibility volume and the media volume, and it is read while this is
   * unset.
   */
  public static final String PREF_SPEECH_STREAM_KEY = "pref_speech_stream";

  public static final String STREAM_VALUE_ACCESSIBILITY = "accessibility";
  public static final String STREAM_VALUE_MEDIA = "media";
  public static final String STREAM_VALUE_RING = "ring";
  public static final String STREAM_VALUE_CALL = "call";

  /** The volumes speech can use, in the order the reading control goes through them. */
  public static final List<String> STREAM_VALUES =
      List.of(STREAM_VALUE_ACCESSIBILITY, STREAM_VALUE_MEDIA, STREAM_VALUE_RING, STREAM_VALUE_CALL);

  /**
   * Set while Backtalk routes its audio to a chosen device, which only accessibility audio follows.
   * Not a user setting.
   */
  public static final String PREF_ROUTE_FORCED_KEY = "pref_audio_route_forced";
  private static final boolean USE_ACCESSIBILITY_STREAM_DEFAULT = true;
  public static final String PREF_SPEAK_IN_PHRASES_KEY = "pref_speak_in_phrases";
  private static final boolean SPEAK_IN_PHRASES_DEFAULT = false;
  private volatile boolean speakInPhrases = SPEAK_IN_PHRASES_DEFAULT;

  /** Plays speech through {@link LowLatencyAudio}, which reaches the speaker sooner. */
  public static final String PREF_LOW_LATENCY_AUDIO_KEY = "pref_low_latency_audio";

  /** Whether the engine of the voice profile used before the current one is kept started. */
  public static final String PREF_KEEP_PREVIOUS_ENGINE_KEY = "pref_keep_previous_voice_engine";

  private volatile boolean lowLatencyAudio = false;

  /**
   * The equalizer values of the voice in use, or null if flat with no effects. See {@link
   * SpeechEqualizer}.
   */
  private volatile SpeechEqualizer.@Nullable Values equalizerValues;

  /** Independent Sonic rate boost multiplier for the voice in use (1.0f = off). */
  private volatile float rateBoostMultiplier = SpeechRateBoost.OFF;

  private volatile boolean groupLongNumbers = LongNumberFormatter.GROUP_LONG_NUMBERS_DEFAULT;
  private volatile int numberRateReductionPercent =
      LongNumberFormatter.NUMBER_RATE_REDUCTION_DEFAULT;
  private volatile int itemPauseMs = ITEM_PAUSE_MS_DEFAULT;

  /**
   * Returns whether low-latency audio is on when the user hasn't chosen. It's off on watches,
   * whose settings don't have the switch.
   */
  public static boolean lowLatencyAudioDefault(Context context) {
    return !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
  }

  public static final String PREF_DEVICE_EFFECTS = "pref_prioritize_device_effects";

  static boolean usesDeviceEffectsPreference(int usage) {
    return usage == AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        || usage == AudioAttributes.USAGE_MEDIA;
  }

  public static int playbackMode(Context context, int usage) {
    boolean phone = lowLatencyAudioDefault(context);
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    if (!prefs.getBoolean(PREF_LOW_LATENCY_AUDIO_KEY, phone)
        || (usesDeviceEffectsPreference(usage) && prefs.getBoolean(PREF_DEVICE_EFFECTS, phone))) {
      return AudioTrack.PERFORMANCE_MODE_NONE;
    }
    return AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
  }

  /** Engines that gave no audio when synthesizing to a file, which speak the usual way. */
  private final Set<String> enginesWithoutFileAudio = ConcurrentHashMap.newKeySet();

  /**
   * Utterances sent to the engine to synthesize for {@link LowLatencyAudio}, by ID, until the
   * engine finishes with them. The engine's callbacks for these go to their streams, and the streams
   * report the utterance's progress as it plays.
   */
  private final Map<String, LowLatencyAudio.SpeechStream> lowLatencyStreams =
      new ConcurrentHashMap<>();

  private static final int MAX_LOW_LATENCY_STREAMS = 100;

  /**
   * The utterance whose low-latency speech is held, mid-word, since a touch interrupted it, or null.
   * If the pause gesture follows, it stays held until speech resumes, and carries on from exactly
   * where it stopped. Otherwise it is dropped after {@link #HELD_SPEECH_TIMEOUT_MS}.
   */
  private volatile @Nullable String heldUtteranceId;

  /**
   * The player holding {@link #heldUtteranceId}'s speech. Kept, rather than got again, because the
   * player for speech changes with the speech volume setting.
   */
  private volatile @Nullable LowLatencyAudio heldPlayer;

  /** When speech was held, so that the pause is not counted as speaking time. */
  private volatile long heldSinceMs;

  /** How long held speech waits for the pause gesture, as long as saved speech waits for it. */
  private static final long HELD_SPEECH_TIMEOUT_MS = 800;

  private final Runnable dropHeldSpeech = this::dropHeldSpeech;

  /** How many utterances {@link #flattenedTexts} keeps, as a flushed one may never end. */
  private static final int MAX_FLATTENED_TEXTS = 32;

  /**
   * Utterances whose text spans, such as punctuation names, were written into their text for
   * engines that ignore spans, by ID, so that word positions are reported in the text as given.
   */
  private final Map<String, TtsSpanText> flattenedTexts =
      Collections.synchronizedMap(
          new LinkedHashMap<String, TtsSpanText>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TtsSpanText> eldest) {
              return size() > MAX_FLATTENED_TEXTS;
            }
          });

  /**
   * How long speech waits after a phone call ends for the audio mode to leave the call. Until then,
   * Android still plays it on the call's output, such as a Bluetooth headset's call audio, which the
   * headset closes a moment later.
   */
  private static final long CALL_END_WAIT_MS = 3_000;

  /** How often the audio mode is checked while speech waits for it. */
  private static final long CALL_END_POLL_MS = 50;

  /** How long after a phone call was last seen that a call audio mode still belongs to it. */
  private static final long CALL_SEEN_MS = 10_000;

  /** When a phone call was last seen active, or 0. */
  private long phoneCallSeenAt;

  /**
   * Whether speech already waited out the call audio mode in place now, which stayed after the
   * call: some phones keep MODE_IN_CALL with no call. Speech doesn't wait for it again until the
   * mode changes or another call starts.
   */
  private boolean callModeOutlasted;

  /** Speech waiting for the audio mode to leave a phone call that ended, in order. */
  private final List<Runnable> afterCallSpeech = new ArrayList<>();

  /** When the first speech in {@link #afterCallSpeech} started waiting. */
  private long afterCallWaitSince;

  private final Runnable speakAfterCall = this::speakAfterCall;

  /** The text of recent utterances, by ID, to match a resumed utterance with its held speech. */
  private final Map<String, CharSequence> utteranceTexts = recentMap();

  /**
   * How far into its text a resumed utterance's held speech carried on, by utterance ID, for recent
   * utterances. Backtalk resumes with the rest of the text, so word positions in the held speech
   * are reported from there.
   */
  private final Map<String, Integer> resumeOffsets = recentMap();

  /** A map that keeps only the last few entries put in it, since only recent speech can resume. */
  private static <V> Map<String, V> recentMap() {
    return Collections.synchronizedMap(
        new java.util.LinkedHashMap<String, V>(16, 0.75f, false) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
            return size() > 8;
          }
        });
  }

  /**
   * How long an engine with nothing else to do may say nothing at all about new speech before it
   * counts as hung, with low-latency audio on. A hung engine takes speech and never makes it, for
   * every app, until its process is restarted, so Backtalk moves to another engine rather than
   * going silent. This is shorter than {@link LowLatencyAudio#STALL_MS}, so a hung engine is not
   * taken for a low-latency failure. With the setting off, the engine plays its own speech, and
   * Backtalk leaves it be.
   */
  private static final long ENGINE_HANG_MS = 3000;

  /** How long an engine that says it is speaking, perhaps for another app, may say nothing. */
  private static final long ENGINE_BUSY_HANG_MS = 20_000;

  /** How long the main thread waits for the engine to say whether it is speaking. */
  private static final long ENGINE_PROBE_WAIT_MS = 800;

  @VisibleForTesting
  enum ProbeState {
    SPEAKING,
    IDLE,
    TIMED_OUT
  }

  /**
   * Asks engines whether they are speaking. A call into an engine waits until the engine answers,
   * which an engine that is stuck never does, so the main thread doesn't make it. Each engine has
   * at most one unanswered question, and a thread stuck on one is not used for the others.
   */
  private static final ThreadPoolExecutor ENGINE_PROBE =
      new ThreadPoolExecutor(
          /* corePoolSize= */ 0,
          /* maximumPoolSize= */ 4,
          /* keepAliveTime= */ 10,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          runnable -> {
            Thread thread = new Thread(runnable, "TtsEngineProbe");
            thread.setDaemon(true);
            return thread;
          });

  /**
   * How long speech plays the usual way after the audio mode changes, such as when a call starts or
   * ends. Engines can say nothing about the first speech after the mode changes for longer than
   * {@link #ENGINE_HANG_MS}.
   */
  private static final long AUDIO_MODE_SETTLE_MS = 10_000;

  /** The audio mode last seen. */
  private volatile int lastAudioMode;

  /** When the audio mode was last seen to change, or 0 if it hasn't changed. */
  private volatile long audioModeChangedAt;

  /**
   * Speech given to the engine since it last reported on any: when the first of it was given, and
   * how many times speech flushed the queue since.
   */
  @VisibleForTesting
  static final class UnansweredSpeech {
    static final int FLUSHES_BEFORE_KEEPING_WAIT = 3;

    private long firstAt;
    private int flushes;

    synchronized long onSpeech(long now, boolean flush) {
      if (firstAt == 0) {
        firstAt = now;
      }
      if (!flush) {
        return 0;
      }
      flushes++;
      return flushes >= FLUSHES_BEFORE_KEEPING_WAIT ? firstAt : 0;
    }

    synchronized void reset() {
      firstAt = 0;
      flushes = 0;
    }
  }

  /**
   * Tracks low-latency engine hang state safely across the Binder worker and callback threads so a
   * late main-thread post or stop/flush cannot arm a false hang timer.
   */
  @VisibleForTesting
  static final class EngineHangTracker {
    static final int MAX_RESPONDED_UTTERANCES = 128;

    private final Object lock = new Object();
    private final Set<String> unfinishedUtterances = new HashSet<>();
    private final UnansweredSpeech unansweredSpeech = new UnansweredSpeech();
    private final LinkedHashMap<String, Boolean> respondedUtterances =
        new LinkedHashMap<String, Boolean>(32, 0.75f, false) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_RESPONDED_UTTERANCES;
          }
        };

    private long generation = 0;
    private long quietSince = 0;
    private @Nullable String quietUtteranceId;

    long currentGeneration() {
      synchronized (lock) {
        return generation;
      }
    }

    long advanceGenerationAndClearPending() {
      synchronized (lock) {
        generation++;
        unfinishedUtterances.clear();
        quietSince = 0;
        quietUtteranceId = null;
        return generation;
      }
    }

    void resetAll() {
      synchronized (lock) {
        generation++;
        unfinishedUtterances.clear();
        respondedUtterances.clear();
        unansweredSpeech.reset();
        quietSince = 0;
        quietUtteranceId = null;
      }
    }

    void removeUtterance(@Nullable String utteranceId) {
      if (utteranceId == null) {
        return;
      }
      synchronized (lock) {
        unfinishedUtterances.remove(utteranceId);
        if (utteranceId.equals(quietUtteranceId)) {
          quietSince = 0;
          quietUtteranceId = null;
        }
      }
    }

    void removeAllUtterances(Collection<String> utteranceIds) {
      synchronized (lock) {
        unfinishedUtterances.removeAll(utteranceIds);
      }
    }

    boolean containsAllUnfinished(Collection<String> utteranceIds) {
      synchronized (lock) {
        return utteranceIds.containsAll(unfinishedUtterances);
      }
    }

    boolean onEngineResponded(@Nullable String utteranceId, boolean finished) {
      if (utteranceId == null) {
        return false;
      }
      synchronized (lock) {
        Boolean previous = respondedUtterances.get(utteranceId);
        respondedUtterances.put(utteranceId, finished || Boolean.TRUE.equals(previous));
        quietSince = 0;
        quietUtteranceId = null;
        unansweredSpeech.reset();
        if (finished) {
          unfinishedUtterances.remove(utteranceId);
        }
        return true;
      }
    }

    /**
     * Records an utterance accepted by the engine and returns the delay in ms for the next hang
     * check, or -1 if no hang check should be scheduled.
     */
    long onSpeechAccepted(
        int queueMode, @Nullable String utteranceId, long watchGeneration, long now) {
      if (utteranceId == null) {
        return -1;
      }
      synchronized (lock) {
        if (watchGeneration != generation) {
          return -1;
        }
        Boolean responded = respondedUtterances.get(utteranceId);
        if (responded != null) {
          if (!responded) {
            unfinishedUtterances.add(utteranceId);
          }
          return -1;
        }
        boolean isFlush = queueMode != QUEUE_ADD;
        boolean idle = isFlush || unfinishedUtterances.isEmpty();
        long keptSince = unansweredSpeech.onSpeech(now, isFlush);
        long delayMs = -1;
        if (isFlush) {
          unfinishedUtterances.clear();
          quietSince = keptSince;
          if (keptSince != 0) {
            quietUtteranceId = utteranceId;
            delayMs = Math.max(0, ENGINE_HANG_MS - (now - keptSince));
          } else {
            quietUtteranceId = null;
          }
        }
        unfinishedUtterances.add(utteranceId);
        if (idle && quietSince == 0) {
          quietUtteranceId = utteranceId;
          quietSince = now;
          delayMs = ENGINE_HANG_MS;
        }
        return delayMs;
      }
    }

    long getQuietSince() {
      synchronized (lock) {
        return quietSince;
      }
    }

    @Nullable String getActiveQuietUtteranceId() {
      synchronized (lock) {
        if (quietSince == 0) {
          return null;
        }
        if (quietUtteranceId != null && respondedUtterances.containsKey(quietUtteranceId)) {
          quietSince = 0;
          quietUtteranceId = null;
          return null;
        }
        return quietUtteranceId;
      }
    }

    void clearQuiet() {
      synchronized (lock) {
        quietSince = 0;
        quietUtteranceId = null;
      }
    }

    @VisibleForTesting
    int respondedCount() {
      synchronized (lock) {
        return respondedUtterances.size();
      }
    }

    @VisibleForTesting
    boolean hasUnfinished(String utteranceId) {
      synchronized (lock) {
        return unfinishedUtterances.contains(utteranceId);
      }
    }
  }

  private final EngineHangTracker engineHangTracker = new EngineHangTracker();

  /**
   * Decides whether a confirmed hang should restart the current engine or switch away. Kept
   * package-private for unit testing.
   */
  @VisibleForTesting
  static boolean shouldSwitchEngineAfterHang(int failuresSoFar, int installedEngineCount) {
    return installedEngineCount > 1 && (failuresSoFar + 1) >= MAX_TTS_FAILURES;
  }

  private final Runnable checkEngineHang = this::checkEngineHang;

  /** What each low-latency utterance said, to say it again the usual way if it gives no audio. */
  private final Map<String, Pair<CharSequence, Bundle>> lowLatencyRequests =
      new ConcurrentHashMap<>();

  /**
   * Low-latency utterances that the engine makes without playing, by ID. Nothing of them is heard
   * unless Backtalk plays the engine's audio, so one that gives none is said again the usual way.
   */
  private final Set<String> unplayedByEngine = ConcurrentHashMap.newKeySet();

  /**
   * The longest text the engine makes without playing it. It makes speech faster than it plays,
   * all of which Backtalk keeps until it is played, so longer text is played by the engine at no
   * volume, which keeps it to the pace of playback.
   */
  private static final int MAX_UNPLAYED_CHARS = 300;

  /** Where the engine writes speech that it makes without playing. */
  private static final File DISCARDED_AUDIO = new File("/dev/null");

  /**
   * Low-latency utterances being said again the usual way, by ID. The engine can still report on
   * the silent first try, which must not reach Backtalk as the utterance's progress, or Backtalk
   * would take it as done before it is heard. So the second try has its own ID, {@link
   * #RESPOKEN_ID_PREFIX} and the utterance's, and reports on the first try are dropped.
   */
  private final Set<String> respokenUtterances = ConcurrentHashMap.newKeySet();

  private static final String RESPOKEN_ID_PREFIX = "respoken:";

  /**
   * Low-latency utterances that got no audio in time after the engine started them, waiting for
   * the engine to finish them, by ID. An engine that passes speech on to other engines plays it
   * itself and gives no audio, so such speech was heard and is said again only if the engine gives
   * audio after all, fails, or stops making speech.
   */
  private final Set<String> stalledInEngine = ConcurrentHashMap.newKeySet();

  /** How the engine ended stalled utterances before they were put in {@link #stalledInEngine}. */
  private final Map<String, Pair<StalledEnd, LowLatencyAudio.SpeechStream>> stalledEnds =
      new ConcurrentHashMap<>();

  private enum StalledEnd {
    DONE,
    STOPPED,
    FAILED
  }

  /** How often an engine with a stalled utterance is checked for still making speech. */
  private static final long STALLED_CHECK_MS = LowLatencyAudio.STALL_MS;

  /**
   * The equalizer for speech that the engine plays, or null before it is needed or if Android has
   * none.
   */
  private @Nullable SessionEqualizer sessionEqualizer;

  /** Whether Android could not make {@link #sessionEqualizer}. */
  private boolean sessionEqualizerFailed;
  public static final String PREF_SWITCH_LANGUAGES_KEY = "pref_switch_languages";
  public static final String PREF_SWITCH_DIALECTS_KEY = "pref_switch_dialects";
  private static final boolean SWITCH_LANGUAGES_DEFAULT = true;
  private static final boolean SWITCH_DIALECTS_DEFAULT = true;
  private @Nullable String preferredTtsEngine;

  private final OnSharedPreferenceChangeListener preferenceChangeListener =
      (sharedPrefs, key) -> {
        if (EmojiVoice.isKey(key)) {
          // Also a voice profile key, handled below too.
          this.emojiVoice.read(sharedPrefs);
        }
        if (LanguageVoices.isKey(key) || SpeechEqualizer.isKey(key)) {
          readLanguageVoices(sharedPrefs);
        }
        if (PREF_TTS_ENGINE_KEY.equals(key)) {
          preferredTtsEngine = readPreferredEngine(sharedPrefs);
          switchingForSettingsProfile = settingsProfileWriting.getAsBoolean();
          try {
            updateDefaultEngine();
          } finally {
            switchingForSettingsProfile = false;
          }
          updateWarmEngines();
        } else if (PREF_USE_ACCESSIBILITY_STREAM_KEY.equals(key)
            || PREF_SPEECH_STREAM_KEY.equals(key)
            || PREF_ROUTE_FORCED_KEY.equals(key)) {
          applyAudioAttributes();
        } else if (CapturePolicy.PREF_KEEP_OFF_CASTS.equals(key)) {
          CapturePolicy.applyToProcess(FailoverTextToSpeech.this.context, sharedPrefs);
          applyAudioAttributes();
          LowLatencyAudio.followMediaAll();
        } else if (PREF_SPEAK_IN_PHRASES_KEY.equals(key)) {
          speakInPhrases = sharedPrefs.getBoolean(key, SPEAK_IN_PHRASES_DEFAULT);
        } else if (LongNumberFormatter.PREF_GROUP_LONG_NUMBERS_KEY.equals(key)) {
          groupLongNumbers =
              sharedPrefs.getBoolean(key, LongNumberFormatter.GROUP_LONG_NUMBERS_DEFAULT);
        } else if (LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY.equals(key)) {
          numberRateReductionPercent =
              LongNumberFormatter.clampRateReductionPercent(
                  sharedPrefs.getInt(key, LongNumberFormatter.NUMBER_RATE_REDUCTION_DEFAULT));
        } else if (PREF_ITEM_PAUSE_MS_KEY.equals(key)) {
          itemPauseMs = clampPauseMs(sharedPrefs.getInt(key, ITEM_PAUSE_MS_DEFAULT));
        } else if (PREF_DEVICE_EFFECTS.equals(key)) {
          applyAudioAttributes();
          LowLatencyAudio.remakeDeviceEffectsTracks();
        } else if (PREF_LOW_LATENCY_AUDIO_KEY.equals(key)) {
          boolean wasOn = lowLatencyAudio;
          lowLatencyAudio =
              sharedPrefs.getBoolean(
                  key, lowLatencyAudioDefault(FailoverTextToSpeech.this.context));
          applyAudioAttributes();
          if (wasOn && !lowLatencyAudio) {
            turnOffLowLatencyAudio();
          } else if (!wasOn && lowLatencyAudio) {
            // Turned on again: engines that failed it before get another chance.
            enginesWithoutFileAudio.clear();
          }
        } else if (PREF_SWITCH_LANGUAGES_KEY.equals(key)
            || PREF_SWITCH_DIALECTS_KEY.equals(key)) {
          readLanguageSwitches(sharedPrefs);
        } else if (SpeechEqualizer.isKey(key)) {
          // Before profile settings, as each profile's equalizer is one of them.
          readEqualizer(sharedPrefs);
        } else if (SpeechRateBoost.isKey(key)) {
          readRateBoost(sharedPrefs);
        } else if (VoiceProfiles.isProfileKey(key)) {
          readVoiceProfile(sharedPrefs);
          updateWarmEngines();
          readEqualizer(sharedPrefs);
          readRateBoost(sharedPrefs);
        } else if (PREF_KEEP_PREVIOUS_ENGINE_KEY.equals(key)) {
          keepPreviousEngine = sharedPrefs.getBoolean(key, false);
          updateWarmEngines();
        }
      };

  /**
   * Says emoji with the voice profile chosen for them. Set in the constructor; not final, as the
   * preference listener above, a lambda, reads it.
   */
  private EmojiVoice emojiVoice;

  /** The voices of languages said with a voice profile of their own, by the profile's ID. */
  private final Map<String, ProfileVoice> languageVoices = new HashMap<>();

  /** Hands over the reports of the emoji and language voices as the main engine's are. */
  private final ProfileVoice.Listener profileVoiceListener =
      new ProfileVoice.Listener() {
        @Override
        public void onStart(String utteranceId) {
          mHandler.onUtteranceStarted(utteranceId);
        }

        @Override
        public void onDone(String utteranceId, boolean success) {
          mHandler.onUtteranceCompleted(utteranceId, success);
        }
      };

  /**
   * Reads the languages and their voice profiles, and connects the engine of each profile, so that
   * switching to it doesn't wait for the engine to start.
   */
  private void readLanguageVoices(SharedPreferences prefs) {
    LanguageVoices.read(prefs);
    Set<String> used = new HashSet<>();
    for (VoiceProfile profile : LanguageVoices.profiles()) {
      used.add(profile.id());
      ProfileVoice voice = languageVoices.get(profile.id());
      if (voice == null) {
        voice = new ProfileVoice(context, mHandler, profileVoiceListener, "LanguageVoice");
        languageVoices.put(profile.id(), voice);
      }
      voice.setProfile(profile, EmojiVoice.profileEqualizer(prefs, profile.id()));
      voice.keepConnected();
    }
    languageVoices
        .entrySet()
        .removeIf(
            entry -> {
              if (used.contains(entry.getKey())) {
                return false;
              }
              entry.getValue().shutdown();
              return true;
            });
  }

  /** Stops what the language voices are saying, or waiting to say. */
  private void stopLanguageVoices() {
    for (ProfileVoice voice : languageVoices.values()) {
      voice.stop();
    }
  }

  /**
   * Returns the language voice to say a fragment with {@code params} with, or null for the main
   * engine. The language voice's parameters are removed from {@code params} if it isn't used.
   */
  private @Nullable ProfileVoice languageVoiceFor(Map<String, String> params) {
    @Nullable String id = params.get(LanguageVoices.SPEECH_PARAM_PROFILE);
    if (id == null) {
      return null;
    }
    @Nullable ProfileVoice voice = languageVoices.get(id);
    if (voice != null && voice.isInUse()) {
      return voice;
    }
    params.remove(LanguageVoices.SPEECH_PARAM_PROFILE);
    params.remove(LanguageVoices.SPEECH_PARAM_RATE);
    params.remove(LanguageVoices.SPEECH_PARAM_PITCH);
    return null;
  }

  /** The number of time the current TTS has failed consecutively. */
  private int ttsFailures;

  /** The package name of the preferred TTS engine. */
  private String defaultTtsEngine;

  /** The package name of the system TTS engine. */
  private String systemTtsEngine;

  /** A temporary TTS used for switching engines. */
  private @Nullable TextToSpeech tempTts;

  /** The engine loading into the temporary TTS. */
  private @Nullable String tempTtsEngine;

  private int tempTtsGeneration;

  /** Whether engines started now are for a change of voice profile. */
  private boolean switchingForVoiceProfile;

  /** Whether the engine loading into the temporary TTS is for a change of voice profile. */
  private boolean tempTtsForVoiceProfile;

  /** Whether the engine in use was started for a change of voice profile. */
  private boolean engineForVoiceProfile;

  /** Whether engines started now are for settings written by a settings profile. */
  private boolean switchingForSettingsProfile;

  /** Whether the engine loading into the temporary TTS is for a settings profile. */
  private boolean tempTtsForSettingsProfile;

  /** Whether the engine in use was started for settings written by a settings profile. */
  private boolean engineForSettingsProfile;

  /** Whether the settings being written now are a settings profile's. */
  private static volatile BooleanSupplier settingsProfileWriting = () -> false;

  /** How long speech waits for an engine that a change of voice profile starts. */
  private static final long MAX_VOICE_PROFILE_ENGINE_WAIT_MS = 3000;

  /** When speech stops waiting for the engine that a change of voice profile starts. */
  private long voiceProfileEngineWaitEnd;

  /**
   * Engines other than the one in use kept started, so that changing to them doesn't wait for them
   * to start and load their voices: those of the voice profiles with {@link
   * VoiceProfiles#KEEP_STARTED} on, and the engine of the voice profile used before the one in use
   * while the screen is on and {@link #PREF_KEEP_PREVIOUS_ENGINE_KEY} is on. Each engine kept
   * started is a process of its own, and some keep audio output open.
   */
  private final Map<String, TextToSpeech> warmEngines = new HashMap<>();

  /** Whether {@link #PREF_KEEP_PREVIOUS_ENGINE_KEY} is on. */
  private boolean keepPreviousEngine;

  /** The engine used before the one in use, or null. */
  private @Nullable String previousEngine;

  /** Whether the screen is on. Engines are only kept started while it is. */
  private boolean screenOn = true;

  private final BroadcastReceiver screenReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
          updateWarmEngines();
        }
      };

  /** The engines in {@link #warmEngines} that have started. */
  private final Set<String> warmEnginesReady = new HashSet<>();

  /** The voices of the engines in {@link #warmEngines}, listed when they started. */
  private final Map<String, Set<Voice>> warmEngineVoices = new HashMap<>();

  /** The rate adjustment specified in {@link Settings}. */
  private float defaultRate;

  /** The pitch adjustment specified in {@link Settings}. */
  private float defaultPitch;

  private final List<FailoverTtsListener> listeners = new ArrayList<>();

  /** Wake lock for keeping the device unlocked while reading */
  private WakeLock wakeLock;

  private final AudioManager audioManager;
  private final TelephonyManager telephonyManager;

  private boolean shouldHandleTtsCallbackInHandlerThread = true;

  /**
   * A buffer of N most recent utterance ids, used to ensure that a recent utterance's completion
   * handler does not unlock a WakeLock used by the currently speaking utterance.
   */
  private final Deque<String> recentUtteranceIds =
      new ConcurrentLinkedDeque<>(); // may contain nulls

  private final @Nullable SpeechCacheManager speechCacheManager;

  public FailoverTextToSpeech(Context context) {
    this(context, /* enableSpeechCache= */ false);
  }

  /**
   * Constructs a {@link FailoverTextToSpeech} instance.
   *
   * @param context the context to use
   * @param enableSpeechCache whether to enable local speech cache
   */
  public FailoverTextToSpeech(Context context, boolean enableSpeechCache) {
    this.context = context;
    binderDispatcher = new TtsBinderDispatcher(mHandler, BINDER_CALL_HANG_TIMEOUT_MS);
    ContextCompat.registerReceiver(
        context, mediaStateMonitor, mediaStateMonitor.getFilter(), RECEIVER_EXPORTED);
    if (enableSpeechCache) {
      HandlerThread handlerThread =
          new HandlerThread("SpeechCacheManager", Process.THREAD_PRIORITY_AUDIO);
      handlerThread.start();
      Looper looper = handlerThread.getLooper();
      speechCacheManager = new SpeechCacheManager(context, looper);
    } else {
      speechCacheManager = null;
    }

    final Uri defaultSynth = Secure.getUriFor(Secure.TTS_DEFAULT_SYNTH);
    final Uri defaultPitch = Secure.getUriFor(Secure.TTS_DEFAULT_PITCH);
    final Uri defaultRate = Secure.getUriFor(Secure.TTS_DEFAULT_RATE);

    resolver = context.getContentResolver();
    resolver.registerContentObserver(defaultSynth, false, mSynthObserver);
    resolver.registerContentObserver(defaultPitch, false, mPitchObserver);
    resolver.registerContentObserver(defaultRate, false, mRateObserver);

    registerGoogleTtsFixCallbacks();

    updateDefaultPitch();
    updateDefaultRate();

    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    emojiVoice = new EmojiVoice(context, mHandler, profileVoiceListener);
    emojiVoice.read(prefs);
    readLanguageVoices(prefs);
    preferredTtsEngine = readPreferredEngine(prefs);
    speakInPhrases = prefs.getBoolean(PREF_SPEAK_IN_PHRASES_KEY, SPEAK_IN_PHRASES_DEFAULT);
    groupLongNumbers =
        prefs.getBoolean(
            LongNumberFormatter.PREF_GROUP_LONG_NUMBERS_KEY,
            LongNumberFormatter.GROUP_LONG_NUMBERS_DEFAULT);
    numberRateReductionPercent =
        LongNumberFormatter.clampRateReductionPercent(
            prefs.getInt(
                LongNumberFormatter.PREF_NUMBER_SPEECH_RATE_REDUCTION_KEY,
                LongNumberFormatter.NUMBER_RATE_REDUCTION_DEFAULT));
    itemPauseMs = clampPauseMs(prefs.getInt(PREF_ITEM_PAUSE_MS_KEY, ITEM_PAUSE_MS_DEFAULT));
    lowLatencyAudio = prefs.getBoolean(PREF_LOW_LATENCY_AUDIO_KEY, lowLatencyAudioDefault(context));
    readLanguageSwitches(prefs);
    keepPreviousEngine = prefs.getBoolean(PREF_KEEP_PREVIOUS_ENGINE_KEY, false);
    VoiceProfiles.setActive(VoiceProfiles.readActive(prefs));
    readEqualizer(prefs);
    SpeechRateBoost.migrate(prefs);
    readRateBoost(prefs);
    prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener);
    CapturePolicy.applyToProcess(context, prefs);
    PowerManager power = context.getSystemService(PowerManager.class);
    screenOn = power == null || power.isInteractive();
    IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
    screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
    ContextCompat.registerReceiver(context, screenReceiver, screenFilter, RECEIVER_NOT_EXPORTED);

    // Updating the default engine reloads the list of installed engines and
    // the system engine. This also loads the default engine.
    updateDefaultEngine();

    // connect to system services
    initWakeLock(context);
    audioManager = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    lastAudioMode = AudioModes.current(audioManager);
    telephonyManager = (TelephonyManager) this.context.getSystemService(Context.TELEPHONY_SERVICE);
  }

  @VisibleForTesting(otherwise = VisibleForTesting.NONE)
  protected @Nullable Looper getSpeechCacheManagerLooper() {
    return speechCacheManager == null ? null : speechCacheManager.getLooper();
  }

  /** Separate function for overriding in unit tests, because WakeLock cannot be mocked. */
  protected void initWakeLock(Context context) {
    wakeLock =
        ((PowerManager) context.getSystemService(Context.POWER_SERVICE))
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, TAG);
  }

  /**
   * Adds a new listener for changes in speaking state.
   *
   * @param listener The listener to add.
   */
  public void addListener(FailoverTtsListener listener) {
    listeners.add(listener);
  }

  /**
   * Removes the given listener.
   *
   * @param listener The listener to remove.
   */
  public void removeListener(FailoverTtsListener listener) {
    listeners.remove(listener);
  }

  /**
   * Whether the text-to-speech engine is ready to speak.
   *
   * @return {@code true} if calling {@link #speak} is expected to succeed.
   */
  public boolean isReady() {
    return (tts != null);
  }

  /**
   * Returns the label for the current text-to-speech engine.
   *
   * @return The localized name of the current engine.
   */
  public @Nullable CharSequence getEngineLabel() {
    return TextToSpeechUtils.getLabelForEngine(context, ttsEngine);
  }

  public static List<String> getInstalledTtsEngines(PackageManager pm) {
    List<String> engines = new ArrayList<>();
    TextToSpeechUtils.reloadInstalledTtsEngines(pm, engines);
    return engines;
  }

  public static String getEngineDisplayName(Context context, String enginePackage) {
    CharSequence label = TextToSpeechUtils.getLabelForEngine(context, enginePackage);
    return (label == null) ? enginePackage : label.toString();
  }

  public static boolean shouldUseAccessibilityStream(Context context) {
    return STREAM_VALUE_ACCESSIBILITY.equals(speechStream(context));
  }

  /** The volume the user chose for speech and sounds, one of {@link #STREAM_VALUES}. */
  public static String chosenSpeechStream(SharedPreferences prefs) {
    String chosen = prefs.getString(PREF_SPEECH_STREAM_KEY, null);
    if (chosen != null && STREAM_VALUES.contains(chosen)) {
      return chosen;
    }
    return prefs.getBoolean(PREF_USE_ACCESSIBILITY_STREAM_KEY, USE_ACCESSIBILITY_STREAM_DEFAULT)
        ? STREAM_VALUE_ACCESSIBILITY
        : STREAM_VALUE_MEDIA;
  }

  /** The volume speech and sounds use now, one of {@link #STREAM_VALUES}. */
  public static String speechStream(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    // Only accessibility audio follows a device that Backtalk routes to. While it routes nowhere,
    // as with the phone speaker chosen and nothing else connected, the user's choice stands.
    if (prefs.getBoolean(PREF_ROUTE_FORCED_KEY, false)) {
      return STREAM_VALUE_ACCESSIBILITY;
    }
    return chosenSpeechStream(prefs);
  }

  /**
   * The audio usage of speech and sounds. The ring volume plays like a ringtone, and the call
   * volume like a call, on the earpiece when no headset is connected.
   */
  public static int speechUsage(Context context) {
    return switch (speechStream(context)) {
      case STREAM_VALUE_MEDIA -> AudioAttributes.USAGE_MEDIA;
      case STREAM_VALUE_RING -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE;
      case STREAM_VALUE_CALL -> AudioAttributes.USAGE_VOICE_COMMUNICATION;
      default -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY;
    };
  }

  public static int getSpeechAudioStream(Context context) {
    return switch (speechStream(context)) {
      case STREAM_VALUE_MEDIA -> AudioManager.STREAM_MUSIC;
      case STREAM_VALUE_RING -> AudioManager.STREAM_RING;
      case STREAM_VALUE_CALL -> AudioManager.STREAM_VOICE_CALL;
      default -> AudioManager.STREAM_ACCESSIBILITY;
    };
  }

  public static @Nullable String getSelectedEngine(Context context) {
    String preferred = readPreferredEngine(SharedPreferencesUtils.getSharedPreferences(context));
    return (preferred != null)
        ? preferred
        : Secure.getString(context.getContentResolver(), Secure.TTS_DEFAULT_SYNTH);
  }

  private static @Nullable String readPreferredEngine(SharedPreferences prefs) {
    String engine = prefs.getString(PREF_TTS_ENGINE_KEY, "");
    return TextUtils.isEmpty(engine) ? null : engine;
  }

  /**
   * Returns the {@link TextToSpeech} instance that is currently being used as the engine.
   *
   * @return The engine instance.
   */
  @SuppressWarnings("UnusedDeclaration") // Used by analytics
  public TextToSpeech getEngineInstance() {
    return tts;
  }

  /**
   * Sets whether to handle TTS callback in handler thread. If {@code false}, the callback will be
   * handled in binder thread.
   */
  public void setHandleTtsCallbackInHandlerThread(boolean shouldHandleTtsCallbackInHandlerThread) {
    this.shouldHandleTtsCallbackInHandlerThread = shouldHandleTtsCallbackInHandlerThread;
  }

  /**
   * Speak the specified text.
   *
   * @param text The text to speak.
   * @param locale Language of the text.
   * @param pitch The pitch adjustment, in the range [0 ... 1].
   * @param rate The rate adjustment, in the range [0 ... 1].
   * @param params The parameters to pass to the text-to-speech engine.
   * @param customFlags to adapt information such as performance features.
   * @param flushGlobalTtsQueue Whether to flush the global TTS queue.
   * @param eventId {@link EventTypeId}
   */
  public void speak(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    if (!TextUtils.isEmpty(text) && (!afterCallSpeech.isEmpty() || callAudioEnding())) {
      if (afterCallSpeech.isEmpty()) {
        afterCallWaitSince = SystemClock.uptimeMillis();
        mHandler.postDelayed(speakAfterCall, CALL_END_POLL_MS);
      }
      LogUtils.d(
          TAG,
          "Speech %s waits for the ended call's audio",
          params.get(Engine.KEY_PARAM_UTTERANCE_ID));
      // Copies: the speech controller fills the same maps again for each later utterance, which
      // would be spoken under this one's ID otherwise.
      Map<String, String> paramsCopy = new HashMap<>(params);
      Map<String, Integer> flagsCopy = customFlags == null ? null : new HashMap<>(customFlags);
      afterCallSpeech.add(
          () ->
              speakNow(
                  text,
                  locale,
                  pitch,
                  rate,
                  paramsCopy,
                  flagsCopy,
                  stream,
                  volume,
                  preventDeviceSleep,
                  flushGlobalTtsQueue,
                  eventId));
      return;
    }
    speakNow(
        text,
        locale,
        pitch,
        rate,
        params,
        customFlags,
        stream,
        volume,
        preventDeviceSleep,
        flushGlobalTtsQueue,
        eventId);
  }

  private void speakNow(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
    addRecentUtteranceId(utteranceId);

    // Handle empty text immediately.
    if (TextUtils.isEmpty(text)) {
      mHandler.onUtteranceCompleted(params.get(Engine.KEY_PARAM_UTTERANCE_ID), /* success= */ true);
      return;
    }
    text = withSpanTextWritten(utteranceId, text);

    if (utteranceId != null
        && params.containsKey(EmojiSpeech.SPEECH_PARAM_EMOJI)
        && emojiVoice.isInUse()) {
      speakEmoji(
          text,
          locale,
          pitch,
          rate,
          params,
          customFlags,
          stream,
          volume,
          preventDeviceSleep,
          flushGlobalTtsQueue,
          eventId);
      return;
    }
    @Nullable ProfileVoice languageVoice = utteranceId == null ? null : languageVoiceFor(params);
    if (languageVoice != null) {
      speakWithLanguageVoice(
          languageVoice,
          text,
          locale,
          pitch,
          rate,
          params,
          customFlags,
          stream,
          volume,
          preventDeviceSleep,
          flushGlobalTtsQueue,
          eventId);
      return;
    }
    if (flushGlobalTtsQueue) {
      // New speech replaces what the emoji and language voices are saying.
      emojiVoice.stop();
      stopLanguageVoices();
    }

    int result;

    volume *= calculateVolumeAdjustment();

    if (preventDeviceSleep) {
      preventDeviceSleep();
    }

    Exception failureException = null;
    try {
      result =
          trySpeak(
              text,
              locale,
              pitch,
              rate,
              params,
              customFlags,
              stream,
              volume,
              flushGlobalTtsQueue,
              eventId);
    } catch (Exception e) {
      failureException = e;
      result = TextToSpeech.ERROR;
      allowDeviceSleep();
    }

    if (result == TextToSpeech.ERROR) {
      attemptTtsFailover(ttsEngine);
    }

    if ((result != TextToSpeech.SUCCESS) && params.containsKey(Engine.KEY_PARAM_UTTERANCE_ID)) {
      if (failureException != null) {
        LogUtils.w(TAG, "Failed to speak %s due to an exception", text);
        failureException.printStackTrace();
      } else {
        LogUtils.w(TAG, "Failed to speak %s", text);
      }

      mHandler.onUtteranceCompleted(params.get(Engine.KEY_PARAM_UTTERANCE_ID), /* success= */ true);
    }
  }

  /**
   * Returns {@code text} with its {@link android.text.style.TtsSpan} texts, such as punctuation
   * names, written in as words. Engines other than Google's and Samsung's read only the plain text,
   * so they would say the punctuation mark itself, or nothing. Held speech carried on with the rest
   * of its text reports positions from the start of the rest, so the rest's own positions map them.
   */
  private CharSequence withSpanTextWritten(@Nullable String utteranceId, CharSequence text) {
    @Nullable TtsSpanText flattened = TtsSpanText.flatten(text);
    CharSequence said = flattened == null ? text : flattened.getText();
    if (utteranceId != null) {
      if (flattened == null) {
        flattenedTexts.remove(utteranceId);
      } else {
        flattenedTexts.put(utteranceId, flattened);
      }
    }
    return said;
  }

  /**
   * Says an emoji fragment with the emoji voice. The main engine's speech is flushed first if the
   * fragment would flush it. If the emoji voice can't say it, the main engine does, with the same
   * arguments.
   */
  private void speakEmoji(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
    // New speech ends a pause.
    dropHeldSpeech();
    if (flushGlobalTtsQueue && tts != null) {
      stopLowLatencySpeech();
      flushEngineAsync("speakEmoji.flush");
    }
    if (preventDeviceSleep) {
      preventDeviceSleep();
    }
    // Copies: the speech controller fills the same maps again for each later utterance.
    Map<String, String> mainParams = new HashMap<>(params);
    mainParams.remove(EmojiSpeech.SPEECH_PARAM_EMOJI);
    Map<String, Integer> mainFlags =
        customFlags == null ? new HashMap<>() : new HashMap<>(customFlags);
    LogUtils.d(TAG, "Saying %s with the emoji voice", utteranceId);
    emojiVoice.speak(
        utteranceId,
        text,
        EmojiSpeech.rate() * defaultRate,
        defaultPitch,
        () ->
            speakNow(
                text,
                locale,
                pitch,
                rate,
                mainParams,
                mainFlags,
                stream,
                volume,
                preventDeviceSleep,
                /* flushGlobalTtsQueue= */ false,
                eventId));
  }

  /**
   * Says a fragment in a language that has a voice profile of its own with that profile's voice.
   * The main engine's speech is flushed first if the fragment would flush it. If the language voice
   * can't say it, the main engine does, with the same arguments.
   */
  private void speakWithLanguageVoice(
      ProfileVoice voice,
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean preventDeviceSleep,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
    // New speech ends a pause.
    dropHeldSpeech();
    if (flushGlobalTtsQueue) {
      emojiVoice.stop();
      if (tts != null) {
        stopLowLatencySpeech();
        flushEngineAsync("speakWithLanguageVoice.flush");
      }
    }
    for (ProfileVoice other : languageVoices.values()) {
      if (other != voice) {
        other.stop();
      }
    }
    if (preventDeviceSleep) {
      preventDeviceSleep();
    }
    float rateFactor = parseFloat(params.get(LanguageVoices.SPEECH_PARAM_RATE), 1f);
    float pitchFactor = parseFloat(params.get(LanguageVoices.SPEECH_PARAM_PITCH), 1f);
    // Copies: the speech controller fills the same maps again for each later utterance.
    Map<String, String> mainParams = new HashMap<>(params);
    mainParams.remove(LanguageVoices.SPEECH_PARAM_PROFILE);
    mainParams.remove(LanguageVoices.SPEECH_PARAM_RATE);
    mainParams.remove(LanguageVoices.SPEECH_PARAM_PITCH);
    Map<String, Integer> mainFlags =
        customFlags == null ? new HashMap<>() : new HashMap<>(customFlags);
    LogUtils.d(TAG, "Saying %s with the voice for %s", utteranceId, locale);
    voice.speak(
        utteranceId,
        text,
        rateFactor * defaultRate,
        pitchFactor * defaultPitch,
        () ->
            speakNow(
                text,
                locale,
                pitch,
                rate,
                mainParams,
                mainFlags,
                stream,
                volume,
                preventDeviceSleep,
                /* flushGlobalTtsQueue= */ false,
                eventId));
  }

  private static float parseFloat(@Nullable String value, float defaultValue) {
    if (value == null) {
      return defaultValue;
    }
    try {
      float parsed = Float.parseFloat(value);
      return Float.isNaN(parsed) || parsed <= 0 ? defaultValue : parsed;
    } catch (NumberFormatException e) {
      return defaultValue;
    }
  }

  /**
   * Whether a phone call has ended but the audio mode still belongs to it. The mode is a call's,
   * and the call is over, and it was a phone call: the mode is a phone call's, or a phone call was
   * seen shortly before. A voice call in an app has a call mode with no phone call.
   */
  private boolean callAudioEnding() {
    int mode = AudioModes.current(audioManager);
    if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) {
      callModeOutlasted = false;
      return false;
    }
    int callState;
    try {
      callState =
          telephonyManager == null ? TelephonyManager.CALL_STATE_IDLE : telephonyManager.getCallState();
    } catch (SecurityException e) {
      // Without the phone permission, the end of a call can't be told.
      return false;
    }
    long now = SystemClock.uptimeMillis();
    if (callState != TelephonyManager.CALL_STATE_IDLE) {
      phoneCallSeenAt = now;
      callModeOutlasted = false;
      return false;
    }
    if (callModeOutlasted) {
      return false;
    }
    return mode == AudioManager.MODE_IN_CALL
        || (phoneCallSeenAt != 0 && now - phoneCallSeenAt < CALL_SEEN_MS);
  }

  /** Speaks the speech that waited, once the ended call's audio mode is gone or after a while. */
  private void speakAfterCall() {
    long waited = SystemClock.uptimeMillis() - afterCallWaitSince;
    if (inCall() && waited < CALL_END_WAIT_MS) {
      mHandler.postDelayed(speakAfterCall, CALL_END_POLL_MS);
      return;
    }
    if (inCall()) {
      // The mode stayed: it isn't the ended call's, so speech doesn't wait for it again.
      phoneCallSeenAt = 0;
      callModeOutlasted = true;
    }
    LogUtils.d(TAG, "Speaking %d utterances after %d ms for the ended call's audio", afterCallSpeech.size(), waited);
    List<Runnable> waiting = new ArrayList<>(afterCallSpeech);
    afterCallSpeech.clear();
    for (Runnable speech : waiting) {
      speech.run();
    }
  }

  /** Drops speech waiting for an ended call's audio mode. */
  private void dropAfterCallSpeech() {
    afterCallSpeech.clear();
    mHandler.removeCallbacks(speakAfterCall);
  }

  /** Adjust volume if we are in a phone call and speaking with phone audio stream */
  private float calculateVolumeAdjustment() {
    float multiple = 1.0f;

    // Accessibility services will eventually have their own audio stream, making this
    // adjustment unnecessary.
    if (!BuildVersionUtils.isAtLeastN()) {

      // If we are in a phone call...
      // (Phone call state is often reported late, missing the first utterance.)
      if (telephonyManager != null) {
        int callState = telephonyManager.getCallState();
        if (callState != TelephonyManager.CALL_STATE_IDLE) {
          // find audio stream volumes
          if (audioManager != null) {
            int volumeMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (volumeMusic <= 0) {
              return 0.0f;
            }
            int volumeVoice = audioManager.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            int maxVolMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int maxVolVoice = audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL);
            float volumeMusicFrac =
                (maxVolMusic <= 0) ? -1.0f : (float) volumeMusic / (float) maxVolMusic;
            float volumeVoiceCallFrac =
                (maxVolVoice <= 0) ? -1.0f : (float) volumeVoice / (float) maxVolVoice;
            // If phone volume is higher than talkback/media volume...
            if (0.0f <= volumeMusicFrac && volumeMusicFrac < volumeVoiceCallFrac) {
              // Reduce effective volume closer to media volume.
              // The UI volume seekbars have an exponential effect on volume,
              // but text-to-speech volume multiple has a linear effect.
              // So take the Nth root of the volume difference to reduce speech
              // volume multiplier exponentially, to match the volume seekbar effect.
              float diff = volumeVoiceCallFrac - volumeMusicFrac;
              float numberDoublingSteps = diff / VOLUME_FRAC_PER_DOUBLING;
              multiple = (float) Math.pow(2.0f, -numberDoublingSteps);
            }
          }
        }
      }
    }
    return multiple;
  }

  /**
   * Keeps the screen on for at most {@link KeepScreenOn#LIMIT_MS}, through the {@link WakeLock} and
   * through {@link KeepScreenOn}, as the wake lock doesn't keep the screen on on some phones.
   */
  private void preventDeviceSleep() {
    if (wakeLock != null && !wakeLock.isHeld()) {
      wakeLock.acquire(KeepScreenOn.LIMIT_MS);
    }
    KeepScreenOn.request(KeepScreenOn.SPEECH);
  }

  /** Releases the {@link WakeLock} and the {@link KeepScreenOn} request of speech. */
  private void allowDeviceSleep() {
    allowDeviceSleep(null);
  }

  private void allowDeviceSleep(@Nullable String completedUtteranceId) {
    boolean isRecent = recentUtteranceIds.contains(completedUtteranceId);
    boolean isLast = Objects.equals(recentUtteranceIds.peekLast(), completedUtteranceId);
    if (completedUtteranceId != null && !isLast && isRecent) {
      return;
    }
    KeepScreenOn.release(KeepScreenOn.SPEECH);
    if (wakeLock != null && wakeLock.isHeld()) {
      try {
        wakeLock.release();
      } catch (RuntimeException unused) {
        // Ignore: already released by timeout.
        // TODO: Log this exception from GoogleLogger.
      }
    }
  }

  private void addRecentUtteranceId(String utteranceId) {
    recentUtteranceIds.add(utteranceId);
    while (recentUtteranceIds.size() > 10) {
      recentUtteranceIds.poll();
    }
  }

  @VisibleForTesting
  public List<String> getRecentUtteranceIds() {
    return Collections.unmodifiableList(new ArrayList<>(recentUtteranceIds));
  }

  /** Stops speech from all applications. No utterance callbacks will be sent. */
  public void stopAll() {
    emojiVoice.stop();
    stopLanguageVoices();
    dropAfterCallSpeech();
    dropHeldSpeech();
    stopLowLatencySpeech();
    allowDeviceSleep();
    flushEngineAsync("stopAll");
  }

  /** Stops all speech that originated from TalkBack. No utterance callbacks will be sent. */
  public void stopFromTalkBack() {
    emojiVoice.stop();
    stopLanguageVoices();
    dropAfterCallSpeech();
    if (holdLowLatencySpeech()) {
      // The engine keeps making the held speech, so it can carry on if speech is paused.
      allowDeviceSleep();
      return;
    }
    stopLowLatencySpeech();
    allowDeviceSleep();
    final TextToSpeech engine = tts;
    if (engine == null) {
      return;
    }
    engineHangTracker.advanceGenerationAndClearPending();
    mHandler.removeCallbacks(checkEngineHang);
    enqueueBinderCommand(
        "stopFromTalkBack",
        /* isFlush= */ true,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            engine.speak("", TextToSpeech.QUEUE_FLUSH, null);
          } catch (RuntimeException e) {
            // Engine may have stopped.
          }
        });
  }

  private void flushEngineAsync(String opName) {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return;
    }
    engineHangTracker.advanceGenerationAndClearPending();
    mHandler.removeCallbacks(checkEngineHang);
    enqueueBinderCommand(
        opName,
        /* isFlush= */ true,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            if (BuildVersionUtils.isM()) {
              engine.speak("", TextToSpeech.QUEUE_FLUSH, null, null);
            }
            engine.speak("", SPEECH_FLUSH_ALL, null);
          } catch (RuntimeException e) {
            // Engine may have stopped.
          }
        });
  }

  private void enqueueBinderCommand(String opName, boolean isFlush, Runnable action) {
    binderDispatcher.enqueue(
        /* flushable= */ false,
        isFlush,
        /* utteranceId= */ null,
        opName,
        action,
        /* onDropped= */ null,
        /* onTimeout= */ null);
  }

  /**
   * Unregisters receivers, observers, and shuts down the text-to-speech engine. No calls should be
   * made to this object after calling this method.
   */
  public void shutdown() {
    // The player outlives this engine, so speech it holds or waits for must not block the next.
    releaseLowLatencyAudio();
    releaseSessionEqualizer();
    emojiVoice.shutdown();
    for (ProfileVoice voice : languageVoices.values()) {
      voice.shutdown();
    }
    languageVoices.clear();
    allowDeviceSleep();
    try {
      context.unregisterReceiver(mediaStateMonitor);
    } catch (IllegalArgumentException ignored) {
      // Already unregistered or never registered.
    }
    try {
      context.unregisterReceiver(screenReceiver);
    } catch (IllegalArgumentException ignored) {
      // Already unregistered or never registered.
    }
    unregisterGoogleTtsFixCallbacks();
    mHandler.removeCallbacksAndMessages(null);

    resolver.unregisterContentObserver(mSynthObserver);
    resolver.unregisterContentObserver(mPitchObserver);
    resolver.unregisterContentObserver(mRateObserver);

    SharedPreferencesUtils.getSharedPreferences(context)
        .unregisterOnSharedPreferenceChangeListener(preferenceChangeListener);

    binderDispatcher.shutdown();
    engineHangTracker.resetAll();
    TextToSpeechUtils.attemptTtsShutdown(tts);
    tts = null;
    cachedTtsVoice = null;

    TextToSpeechUtils.attemptTtsShutdown(tempTts);
    tempTts = null;
    for (TextToSpeech warm : warmEngines.values()) {
      TextToSpeechUtils.attemptTtsShutdown(warm);
    }
    warmEngines.clear();
    warmEnginesReady.clear();
    warmEngineVoices.clear();
    if (speechCacheManager != null) {
      speechCacheManager.shutDown();
    }
  }

  /**
   * Primes the TTS engine for the selected voice. This is recommended to minimize latency on first
   * synthesis.
   */
  public void primeTtsEngine() {
    if (tts == null) {
      addListener(
          new FailoverTtsListener() {
            @Override
            public void onTtsInitialized(boolean wasSwitchingEngines, String enginePackageName) {
              primeTtsEngineInternal();
            }

            @Override
            public void onUtteranceRangeStarted(String utteranceId, int start, int end) {}

            @Override
            public void onUtteranceCompleted(String utteranceId, boolean success) {}
          });
    } else {
      primeTtsEngineInternal();
    }
  }

  private void primeTtsEngineInternal() {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return;
    }
    enqueueBinderCommand(
        "primeTtsEngine",
        /* isFlush= */ false,
        () -> {
          if (engine != tts) {
            return;
          }
          File tempFile = null;
          try {
            tempFile = File.createTempFile("tmpsynthesize", null, context.getCacheDir());
            engine.synthesizeToFile("1 2 3", null, tempFile, "tmpsynthesize");
          } catch (IOException | RuntimeException e) {
            LogUtils.w(TAG, "Exception during TTS init:", e);
          } finally {
            if (tempFile != null) {
              tempFile.delete();
            }
          }
        });
  }

  /**
   * Attempts to speak the specified text.
   *
   * @param text to speak, must be under 3999 chars.
   * @param locale language to speak with. Use default language if it's null.
   * @param pitch to speak text in.
   * @param rate to speak text in.
   * @param params to the TTS.
   * @param customFlags to adapt information such as performance features.
   * @param flushGlobalTtsQueue If the global TTS queue should be flushed.
   * @param eventId event id
   * @return The result of speaking the specified text.
   */
  private int trySpeak(
      CharSequence text,
      @Nullable Locale locale,
      float pitch,
      float rate,
      Map<String, String> params,
      Map<String, Integer> customFlags,
      int stream,
      float volume,
      boolean flushGlobalTtsQueue,
      EventId eventId) {
    if (tts == null) {
      return TextToSpeech.ERROR;
    }

    float effectivePitch = (pitch * defaultPitch);
    float effectiveRate;
    if (customFlags.containsKey(RATE_PARAMETER_TYPE)
        && customFlags.get(RATE_PARAMETER_TYPE) == ABSOLUTE) {
      effectiveRate = rate;
    } else {
      effectiveRate = rate * defaultRate;
    }

    requestRate =
        lowLatencyAudio && rateBoostMultiplier > 1.0001f
            ? effectiveRate * rateBoostMultiplier
            : effectiveRate;
    synchronized (ttsLock) {
      locale = localeToSpeak(locale);
      String utteranceId = params.get(Engine.KEY_PARAM_UTTERANCE_ID);
      boolean isLocaleAttached = locale != null;
      Locale previousLocale = localeInUse != null ? localeInUse : getUsedLocale();
      boolean changeLocale = false;
      int queueMode = flushGlobalTtsQueue ? SPEECH_FLUSH_ALL : QUEUE_ADD;
      SpeechCacheManager speechCacheManager = usableSpeechCache();
      if (isLocaleAttached
          && speechCacheManager != null
          && speechCacheManager.hasCache(
              utteranceId, text, locale, queueMode, effectivePitch, effectiveRate)) {
        LogUtils.d(TAG, "cached speech available, don't need to change locale");
      } else if (isLocaleAttached && !locale.equals(mLastUtteranceLocale)) {
        localeInUse = locale;
        mLastUtteranceLocale = locale;
        changeLocale = true;
      } else if (!isLocaleAttached && (mLastUtteranceLocale != null)) {
        mLastUtteranceLocale = null;
        localeInUse = ensureSupportedLocale();
        changeLocale = true;
      }
      int changeLocaleAction = Performance.CHANGE_LOCALE_NONE;
      if (changeLocale) {
        changeLocaleAction = getChangeLocaleAction(previousLocale);
      }
      UtteranceInfoCombo.Builder utteranceInfoCombo =
          UtteranceInfoCombo.builder(text, localeInUse, isLocaleAttached, changeLocaleAction)
              .setFlushGlobalTtsQueue(flushGlobalTtsQueue);

      if ((text instanceof Spannable spannable)) {
        IdentifierSpan[] identifierSpans =
            spannable.getSpans(0, text.length(), IdentifierSpan.class);
        if (identifierSpans.length > 0) {
          utteranceInfoCombo.setIsSeparatorInUtterance(true);
          for (IdentifierSpan identifierSpan : identifierSpans) {
            spannable.removeSpan(identifierSpan);
          }
        }
      }

      if (customFlags.get(AGGRESSIVE_CHUNK) != null
          && customFlags.get(AGGRESSIVE_CHUNK) == VALUE_ON) {
        utteranceInfoCombo.setIsAggressiveChunking(true);
      }
      UtteranceInfoCombo utteranceInfo = utteranceInfoCombo.build();
      for (FailoverTtsListener mListener : listeners) {
        mListener.onBeforeUtteranceRequested(utteranceId, utteranceInfo);
      }
      int result =
          speak(
              text,
              locale,
              params,
              utteranceId,
              effectivePitch,
              effectiveRate,
              stream,
              volume,
              utteranceInfo,
              eventId);

      if (result != TextToSpeech.SUCCESS) {
        localeInUse = ensureSupportedLocale();
      }

      LogUtils.d(TAG, "Speak call for %s returned %d", utteranceId, result);
      return result;
    }
  }

  @ChangeLocaleAction
  private int getChangeLocaleAction(Locale previousLocale) {
    if (Objects.equals(localeInUse, previousLocale)) {
      return Performance.CHANGE_LOCALE_SAME;
    }
    if (localeInUse == null) {
      return Performance.CHANGE_LOCALE_UNDEFINED;
    }
    if (previousLocale != null
        && Objects.equals(previousLocale.getLanguage(), localeInUse.getLanguage())) {
      return Performance.CHANGE_LOCALE_SAME_LANGUAGE;
    }
    return Performance.CHANGE_LOCALE_DIFFERENT;
  }

  private int speak(
      CharSequence text,
      Locale locale,
      Map<String, String> params,
      String utteranceId,
      float pitch,
      float rate,
      int stream,
      float volume,
      UtteranceInfoCombo utteranceInfoCombo,
      EventId eventId) {
    Bundle bundle = new Bundle();

    if (params != null) {
      for (String key : params.keySet()) {
        bundle.putString(key, params.get(key));
      }
    }

    bundle.putInt(SpeechParam.PITCH, (int) (pitch * 100));
    bundle.putInt(SpeechParam.RATE, (int) (rate * 100));
    bundle.putInt(Engine.KEY_PARAM_STREAM, stream);
    bundle.putFloat(SpeechParam.VOLUME, volume);
    int equalizerSession = equalizerSession();
    if (equalizerSession != 0) {
      // For speech the engine plays: low-latency speech is filtered by its stream.
      bundle.putInt(Engine.KEY_PARAM_SESSION_ID, equalizerSession);
    }
    // When the language in use in not available, TTS will use en-us as the fallback locale.
    bundle.putString(SpeechParam.FALLBACK_LOCALE, "true");

    ensureQueueFlush();

    int queueMode =
        utteranceInfoCombo.flushGlobalTtsQueue() ? SPEECH_FLUSH_ALL : TextToSpeech.QUEUE_ADD;

    // Track latency from event received to feedback queued.
    if (eventId != null && utteranceId != null) {
      Performance.getInstance().onFeedbackQueued(eventId, utteranceId, utteranceInfoCombo);
    }

    final @Nullable Locale requestedLocale = locale;
    if (locale == null) {
      locale = localeInUse != null ? localeInUse : getUsedLocale();
    }

    return speakWithCacheOrTts(utteranceId, text, queueMode, locale, requestedLocale, bundle);
  }

  /**
   * Returns the audio session for the engine to play speech on, with the equalizer in use on it, or
   * 0 if the equalizer is flat or off or Android has no effect for it.
   */
  private int equalizerSession() {
    SpeechEqualizer.@Nullable Values values = equalizerValues;
    if (values == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
      return 0;
    }
    if (sessionEqualizer == null && !sessionEqualizerFailed) {
      sessionEqualizer = SessionEqualizer.create(context);
      sessionEqualizerFailed = sessionEqualizer == null;
    }
    @Nullable SessionEqualizer equalizer = sessionEqualizer;
    if (equalizer == null) {
      return 0;
    }
    if (!equalizer.setValues(values)) {
      // Made again for the next speech.
      releaseSessionEqualizer();
      return 0;
    }
    return equalizer.getSessionId();
  }

  /** Frees the equalizer effect for speech the engine plays, until it is needed again. */
  private void releaseSessionEqualizer() {
    if (sessionEqualizer != null) {
      sessionEqualizer.release();
      sessionEqualizer = null;
    }
  }

  /** Reads the equalizer in use, and frees its effect if there is none. */
  private void readEqualizer(SharedPreferences prefs) {
    equalizerValues = SpeechEqualizer.inUse(prefs);
    if (equalizerValues == null) {
      releaseSessionEqualizer();
    }
  }

  private void readRateBoost(SharedPreferences prefs) {
    rateBoostMultiplier = SpeechRateBoost.activeMultiplier(prefs);
  }

  /**
   * Whether hybrid rate boost can currently process speech from the active TTS engine through
   * {@link LowLatencyAudio}.
   */
  public boolean supportsRateBoost() {
    return SpeechRateBoost.isDeviceSupported(context)
        && lowLatencyAudio
        && (ttsEngine == null || !enginesWithoutFileAudio.contains(ttsEngine));
  }

  private static void readLanguageSwitches(SharedPreferences prefs) {
    LanguageSwitch.setSwitches(
        prefs.getBoolean(PREF_SWITCH_LANGUAGES_KEY, SWITCH_LANGUAGES_DEFAULT),
        prefs.getBoolean(PREF_SWITCH_DIALECTS_KEY, SWITCH_DIALECTS_DEFAULT));
  }

  /** Returns the language to speak text marked as {@code locale} in, by the language switches. */
  private static @Nullable Locale localeToSpeak(@Nullable Locale locale) {
    Locale toSpeak = LanguageSwitch.localeToSpeak(locale);
    if (!Objects.equals(toSpeak, locale)) {
      LogUtils.v(TAG, "Speaking text marked as %s in %s", locale, toSpeak);
    }
    return toSpeak;
  }

  /**
   * The language of the voice profile's voice, once set, or of its language setting until then.
   * Null when it has neither.
   */
  private volatile @Nullable Locale profileVoiceLanguage;

  /**
   * Tells LanguageSwitch the language unmarked text is spoken in: the voice profile's, while one
   * is in use, else the one attemptRestorePreferredLocale sets.
   */
  private void updateVoiceLanguage() {
    @Nullable Locale profileLanguage =
        VoiceProfiles.isProfileActive() ? profileVoiceLanguage : null;
    LanguageSwitch.setVoiceLanguage(
        profileLanguage != null
            ? profileLanguage
            : (mDefaultLocale != null ? mDefaultLocale : mSystemLocale));
  }

  /** The current engine's voices, for {@link #findVoice}, or null until they're needed. */
  private @Nullable Set<Voice> engineVoices;

  /**
   * A voice {@link #findVoice} didn't find even after listing the voices again, so that it isn't
   * listed again for every utterance. Cleared with {@link #engineVoices}, when the engine changes.
   */
  private @Nullable String missingVoice;

  /**
   * The voice profile's voice that couldn't be set on the engine in use, or null. An engine that has
   * just started may not have loaded its voices yet, so it lists none or refuses the voice, and its
   * default voice is used instead; {@link #retryProfileVoice} sets the voice again until it works.
   */
  private @Nullable String unsetProfileVoice;

  /** How many times {@link #unsetProfileVoice} has been set again. */
  private int profileVoiceRetries;

  /** Times {@link #unsetProfileVoice} is set again: every 250 ms for 2 s, then every second. */
  private static final int PROFILE_VOICE_FAST_RETRIES = 8;

  private static final int PROFILE_VOICE_MAX_RETRIES = 21;

  private final Runnable retryProfileVoice = this::retryProfileVoice;

  /** Stops setting {@link #unsetProfileVoice} again. Call with {@link #ttsLock}. */
  private void clearUnsetProfileVoice() {
    unsetProfileVoice = null;
    profileVoiceRetries = 0;
    mHandler.removeCallbacks(retryProfileVoice);
  }

  private void scheduleProfileVoiceRetry() {
    mHandler.postDelayed(
        retryProfileVoice, profileVoiceRetries < PROFILE_VOICE_FAST_RETRIES ? 250 : 1000);
  }

  /** Sets the voice profile's voice again, if it couldn't be set when its engine started. */
  private void retryProfileVoice() {
    VoiceProfile profile = VoiceProfiles.active();
    final TextToSpeech engine = tts;
    final int retries;
    synchronized (ttsLock) {
      if (unsetProfileVoice == null) {
        return;
      }
      if (engine == null || profile == null || !unsetProfileVoice.equals(profile.voice())) {
        clearUnsetProfileVoice();
        return;
      }
      retries = ++profileVoiceRetries;
      if (retries >= PROFILE_VOICE_MAX_RETRIES) {
        LogUtils.w(TAG, "Gave up setting voice profile voice %s", unsetProfileVoice);
        return;
      }
      // The engine may have listed its voices before it loaded them all.
      engineVoices = null;
      missingVoice = null;
    }
    setProfileVoice(profile);
    scheduleProfileVoiceRetry();
    LogUtils.d(TAG, "Retrying voice profile voice (%d)", retries);
  }

  /** Whether long text is sent a sentence at a time, by the voice profile in use if any. */
  private boolean speaksInPhrases() {
    VoiceProfile profile = VoiceProfiles.active();
    return profile != null ? profile.phrases() : speakInPhrases;
  }

  /**
   * Returns the speech cache, or null if there is none, a voice profile is in use or the equalizer
   * is set. The cache keeps speech by language, not by voice, so it could play speech made in
   * another voice, and plays it on its own track, which the equalizer doesn't filter.
   */
  private @Nullable SpeechCacheManager usableSpeechCache() {
    return VoiceProfiles.isProfileActive()
            || equalizerValues != null
            || rateBoostMultiplier > 1.0001f
        ? null
        : speechCacheManager;
  }

  /**
   * Reads the voice profile in use, and moves to its engine and voice if they changed. Changes to
   * its volume, rate and pitch are applied by the speech controller.
   */
  private void readVoiceProfile(SharedPreferences prefs) {
    VoiceProfile previous = VoiceProfiles.active();
    VoiceProfile profile = VoiceProfiles.readActive(prefs);
    VoiceProfiles.setActive(profile);
    if (profile == null ? previous == null : profile.sameVoiceAs(previous)) {
      return;
    }
    LogUtils.i(TAG, "Voice profile: %s", profile == null ? "default" : profile.name());
    synchronized (ttsLock) {
      clearUnsetProfileVoice();
    }
    // Until its engine sets its voice.
    profileVoiceLanguage =
        profile == null || profile.language().isEmpty()
            ? null
            : LanguageVoices.normalized(Locale.forLanguageTag(profile.language()));
    updateVoiceLanguage();
    if (profile != null && speechCacheManager != null) {
      // Speech from the cache was made in the voice in use until now, and speech queued behind it
      // would set its language over the profile's voice.
      notifyInterruptedForSuspendQueue();
      speechCacheManager.stopSpeaking();
    }
    cancelEngineSwitchAwayFrom(getTargetEngine());
    // A new engine sets its voice once it starts.
    switchingForVoiceProfile = true;
    try {
      updateDefaultEngine();
    } finally {
      switchingForVoiceProfile = false;
    }
    if (tts != null && isStartingVoiceProfileEngine()) {
      // Speech waits for the new engine, so nothing more is said in the old voice.
      stopFromTalkBack();
    }
    if (tts != null && tempTts == null) {
      synchronized (ttsLock) {
        cachedTtsLocale = null;
        unsupportedLocales.clear();
        mLastUtteranceLocale = null;
        missingVoice = null;
      }
      if (profile == null) {
        final TextToSpeech engine = tts;
        enqueueBinderCommand(
            "resetDefaultVoice",
            /* isFlush= */ false,
            () -> {
              if (engine != tts) {
                return;
              }
              try {
                Voice engineDefault = engine.getDefaultVoice();
                if (engineDefault != null) {
                  engine.setVoice(engineDefault);
                  cachedTtsVoice = engineDefault;
                }
              } catch (RuntimeException e) {
                LogUtils.e(TAG, "Failed to reset the voice: %s", e.toString());
              }
            });
      }
      localeInUse = ensureSupportedLocale();
    }
  }

  /**
   * Sets the voice of a voice profile: its voice, else its language's default voice, else the
   * engine's default voice.
   *
   * @return the voice's language, or null if no voice could be set
   */
  private @Nullable Locale attemptSetProfileVoice(VoiceProfile profile) {
    @Nullable Locale language = setProfileVoice(profile);
    if (language != null) {
      // Language detection compares text with the language the profile's voice speaks, not with
      // Karsa default's.
      profileVoiceLanguage = LanguageVoices.normalized(language);
      updateVoiceLanguage();
    }
    return language;
  }

  /** Does the work of {@link #attemptSetProfileVoice} asynchronously on the Binder worker. */
  private @Nullable Locale setProfileVoice(VoiceProfile profile) {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return null;
    }
    @Nullable Locale fallback =
        profile.language().isEmpty() ? null : Locale.forLanguageTag(profile.language());
    synchronized (ttsLock) {
      mLastUtteranceLocale = null;
      cachedTtsLocale = null;
      unsupportedLocales.clear();
    }
    enqueueBinderCommand(
        "setProfileVoice",
        /* isFlush= */ false,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            Voice voice = findVoiceOnWorker(engine, profile.voice());
            if (voice != null && engine.setVoice(voice) == TextToSpeech.SUCCESS) {
              LogUtils.i(TAG, "Voice profile voice: %s", voice.getName());
              cachedTtsVoice = voice;
              Locale voiceLocale = voice.getLocale();
              synchronized (ttsLock) {
                clearUnsetProfileVoice();
                cachedTtsLocale = voiceLocale;
              }
              if (voiceLocale != null) {
                mHandler.post(
                    () -> {
                      if (engine == tts) {
                        profileVoiceLanguage = LanguageVoices.normalized(voiceLocale);
                        updateVoiceLanguage();
                      }
                    });
              }
              return;
            }
            if (!profile.voice().isEmpty()) {
              mHandler.post(
                  () -> {
                    if (engine != tts) {
                      return;
                    }
                    synchronized (ttsLock) {
                      if (!profile.voice().equals(unsetProfileVoice)) {
                        clearUnsetProfileVoice();
                        unsetProfileVoice = profile.voice();
                        scheduleProfileVoiceRetry();
                      }
                    }
                  });
            }
            if (fallback != null && !isNotAvailableStatus(engine.setLanguage(fallback))) {
              LogUtils.i(TAG, "Voice profile language: %s", fallback);
              synchronized (ttsLock) {
                cachedTtsLocale = fallback;
              }
              mHandler.post(
                  () -> {
                    if (engine == tts) {
                      profileVoiceLanguage = LanguageVoices.normalized(fallback);
                      updateVoiceLanguage();
                    }
                  });
              return;
            }
            Voice engineDefault = engine.getDefaultVoice();
            if (engineDefault != null && engine.setVoice(engineDefault) == TextToSpeech.SUCCESS) {
              LogUtils.i(TAG, "Voice profile voice: engine default %s", engineDefault.getName());
              cachedTtsVoice = engineDefault;
              Locale defaultLocale = engineDefault.getLocale();
              synchronized (ttsLock) {
                cachedTtsLocale = defaultLocale;
              }
              if (defaultLocale != null) {
                mHandler.post(
                    () -> {
                      if (engine == tts) {
                        profileVoiceLanguage = LanguageVoices.normalized(defaultLocale);
                        updateVoiceLanguage();
                      }
                    });
              }
              return;
            }
          } catch (RuntimeException e) {
            LogUtils.e(TAG, "Failed to set the voice profile's voice: %s", e.toString());
          }
          LogUtils.e(TAG, "No voice for voice profile %s", profile.name());
        });
    return fallback;
  }

  /**
   * Returns cached voices immediately, or probes the engine with a bounded wait so a stalled
   * engine cannot block the main thread.
   */
  public @Nullable Set<Voice> getVoices() {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return null;
    }
    synchronized (ttsLock) {
      if (engineVoices != null) {
        return engineVoices;
      }
    }
    try {
      Future<Set<Voice>> probe =
          ENGINE_PROBE.submit(
              () -> {
                try {
                  Set<Voice> voices = engine.getVoices();
                  if (voices != null && engine == tts) {
                    synchronized (ttsLock) {
                      engineVoices = voices;
                    }
                  }
                  return voices;
                } catch (Throwable t) {
                  LogUtils.w(TAG, "getVoices failed: %s", t);
                  return null;
                }
              });
      return probe.get(ENGINE_PROBE_WAIT_MS, TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      LogUtils.w(TAG, "TTS engine %s didn't list voices in %d ms", ttsEngine, ENGINE_PROBE_WAIT_MS);
      return null;
    } catch (ExecutionException | CancellationException | RejectedExecutionException e) {
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  /** Returns the engine's installed voice called {@code name}, or null if missing. */
  private @Nullable Voice findVoiceOnWorker(TextToSpeech engine, String name) {
    if (name.isEmpty()) {
      return null;
    }
    Set<Voice> cached;
    synchronized (ttsLock) {
      if (name.equals(missingVoice)) {
        return null;
      }
      cached = engineVoices;
    }
    boolean listed = false;
    if (cached == null) {
      cached = engine.getVoices();
      listed = true;
      synchronized (ttsLock) {
        if (engine == tts) {
          engineVoices = cached;
        }
      }
    }
    Voice voice = findVoice(cached, name);
    if (voice == null && !listed) {
      cached = engine.getVoices();
      synchronized (ttsLock) {
        if (engine == tts) {
          engineVoices = cached;
        }
      }
      voice = findVoice(cached, name);
    }
    if (voice == null) {
      LogUtils.w(TAG, "Voice %s is not installed", name);
      synchronized (ttsLock) {
        if (engine == tts) {
          missingVoice = name;
        }
      }
    }
    return voice;
  }

  /** Returns the voice called {@code name} in {@code voices}, unless it needs downloading. */
  private static @Nullable Voice findVoice(@Nullable Set<Voice> voices, String name) {
    if (voices != null) {
      for (Voice voice : voices) {
        if (voice != null && name.equals(voice.getName())) {
          Set<String> features = voice.getFeatures();
          boolean installed =
              features == null
                  || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
          return installed ? voice : null;
        }
      }
    }
    return null;
  }

  private Locale getUsedLocale() {
    synchronized (ttsLock) {
      return cachedTtsLocale;
    }
  }

  private final PlaybackStateListener playbackStateListener =
      new PlaybackStateListener() {
        @Override
        public void onStateChanged(@Nullable String utteranceId, int state) {
          if ((state == SpeechCachePlayer.STATE_START)) {
            utteranceProgressCallback.onStart(utteranceId);
          } else if (state == SpeechCachePlayer.STATE_READY) {
            utteranceProgressCallback.onAudioCacheAvailable(utteranceId);
          } else if (state == SpeechCachePlayer.STATE_COMPLETED) {
            // Consume the speeches with queue_MODE_ADD.
            List<SpeakRequest> suspendQueueCopy = new ArrayList<>(suspendQueue);
            suspendQueue.clear();
            for (SpeakRequest speakRequest : suspendQueueCopy) {
              LogUtils.d(TAG, "consume suspend queue speakRequest= %s: ", speakRequest);
              mHandler.post(() -> speakSuspended(speakRequest));
            }
            mHandler.onUtteranceCompleted(utteranceId, /* success= */ true);
          } else if (state == SpeechCachePlayer.STATE_STOPPED) {
            mHandler.onUtteranceCompleted(utteranceId, /* success= */ false);
          }
        }
      };

  private final List<SpeakRequest> suspendQueue = Collections.synchronizedList(new ArrayList<>());

  /**
   * Speaks a request that waited for cached speech, under its own utterance ID, so that its own
   * start and end are reported. One the engine can't take is reported interrupted.
   */
  private void speakSuspended(SpeakRequest request) {
    if (isReady()) {
      if (ttsSpeak(
              request.text,
              request.queueMode,
              request.bundle,
              request.utteranceId,
              rateBoostMultiplier,
              request.locale)
          == TextToSpeech.SUCCESS) {
        return;
      }
    }
    utteranceProgressCallback.onStop(request.utteranceId, true);
  }

  /**
   * Speaks the text with cache if possible, otherwiase fallback to {@link
   * TextToSpeech#speak(CharSequence, int, Bundle, String)}} and drop the suspend queue if needed.
   * If the queue mode is {@link TextToSpeech#QUEUE_ADD} and the cache is speaking, the speech will
   * be added to the {@link #suspendQueue} and speaks until the cache is spoken completed.
   *
   * @param utteranceId the id to know status of the utterance when the callback is called.
   * @param text the text to speak
   * @param queueMode The queue mode to use.
   * @param locale the locale to use
   * @param bundle The bundle to use.
   * @return The result of speaking the text.
   */
  private int speakWithCacheOrTts(
      String utteranceId,
      CharSequence text,
      int queueMode,
      Locale locale,
      @Nullable Locale requestedLocale,
      Bundle bundle) {
    if (heldUtteranceId != null) {
      if (resumeHeldSpeech(utteranceId, text)) {
        return TextToSpeech.SUCCESS;
      }
      // New speech ends a pause.
      dropHeldSpeech();
    }
    if (utteranceId != null) {
      utteranceTexts.put(utteranceId, text);
    }
    SpeechCacheManager speechCacheManager =
        (groupLongNumbers || numberRateReductionPercent > 0)
                && LongNumberFormatter.hasFormattableNumber(text)
            ? null
            : usableSpeechCache();
    if (speechCacheManager == null) {
      return speakInChunks(text, queueMode, bundle, utteranceId, locale, requestedLocale);
    }

    if (speechCacheManager.isSpeaking()) {
      if (queueMode == TextToSpeech.QUEUE_ADD) {
        LogUtils.d(TAG, "speakWithCacheOrTts -- speaking cache, play %s later", utteranceId);
        SpeakRequest speakRequest =
            new SpeakRequest(requestedLocale, text, queueMode, bundle, utteranceId);
        suspendQueue.add(speakRequest);
        return TextToSpeech.SUCCESS;
      } else {
        LogUtils.d(
            TAG,
            "speaking cache, speak %s now and clean queue size %s: ",
            utteranceId,
            suspendQueue.size());
        notifyInterruptedForSuspendQueue();
        // speak next speech immediately
        if (speechCacheManager.speakWithSpeechCachePlayer(
            utteranceId, queueMode, text, bundle, playbackStateListener, locale)) {
          flushEngineAsync("speakWithCacheOrTts.flush");
          return TextToSpeech.SUCCESS;
        }
        LogUtils.d(TAG, "tts.speak, utteranceId =" + utteranceId);
        return speakInChunks(text, queueMode, bundle, utteranceId, locale, requestedLocale);
      }
    } else {
      if (speechCacheManager.speakWithSpeechCachePlayer(
          utteranceId, queueMode, text, bundle, playbackStateListener, locale)) {
        flushEngineAsync("speakWithCacheOrTts.flush");
        return TextToSpeech.SUCCESS;
      }
      LogUtils.d(TAG, "tts.speak, utteranceId =" + utteranceId);
      return speakInChunks(text, queueMode, bundle, utteranceId, locale, requestedLocale);
    }
  }

  /** Marks the utterance ID of one piece of a split utterance. */
  private static final String CHUNK_ID_SEPARATOR = "#chunk";

  /** Maximum chunks kept in flight in the TTS engine at once during low-latency pipelining. */
  private static final int PIPELINED_CHUNKS_IN_FLIGHT = 3;

  /** Upper bound on queued follow-up chunks waiting behind in-flight pieces. */
  private static final int MAX_PENDING_CHUNKS = 256;

  /** One queued piece of a split utterance, by its own utterance ID. */
  private record SpeechChunk(String utteranceId, int offset, boolean first, boolean last) {}

  private record QueuedChunk(
      long generation,
      String utteranceId,
      String chunkId,
      CharSequence text,
      Bundle bundle,
      int offset,
      boolean first,
      boolean last,
      float sonicSpeed) {}

  private record PreparedPiece(Bundle bundle, float sonicSpeed) {}

  private final Map<String, SpeechChunk> speechChunks = new ConcurrentHashMap<>();
  private final Object pendingChunkLock = new Object();
  private final ArrayDeque<QueuedChunk> pendingChunks = new ArrayDeque<>();
  private long chunkGeneration = 0L;

  /** Estimates progress through speech from engines that report no word positions. */
  private final SpeechProgressEstimator progressEstimator = new SpeechProgressEstimator();

  /** The rate of the speech being sent, for {@link #progressEstimator}. */
  private volatile float requestRate = 1f;

  /**
   * Reports an estimate of how far the speaking utterance has got, as a word range, so that paused
   * speech resumes near where it stopped. Does nothing when the engine reports word positions
   * itself, or the speech was sent in pieces, which report their own progress. Call this on the
   * thread that handles utterance callbacks, just before saving the speech to resume.
   */
  public void reportEstimatedProgress() {
    String utteranceId = progressEstimator.currentUtteranceId();
    int offset = progressEstimator.estimateResumeOffset(SystemClock.uptimeMillis());
    // Held speech that resumed is reported from where it resumed, not the start of its text.
    @Nullable Integer resumedAt = utteranceId == null ? null : resumeOffsets.get(utteranceId);
    if (resumedAt != null) {
      offset -= resumedAt;
    }
    if (utteranceId != null && offset > 0) {
      handleUtteranceRangeStarted(utteranceId, offset, offset);
    }
  }

  private boolean isRateBoostActive() {
    return lowLatencyPlayer() != null && rateBoostMultiplier > 1.0001f;
  }

  /**
   * Builds the ordered speech pieces for {@code text}, applying long-number digit formatting first
   * and sentence chunking when requested by phrase mode or active rate boost.
   */
  @VisibleForTesting
  static List<LongNumberFormatter.Piece> buildSpeechPieces(
      CharSequence text,
      Locale locale,
      int incomingPauseMs,
      int itemPauseMs,
      boolean groupLongNumbers,
      boolean slowDownNumbers,
      boolean splitPhrases,
      boolean splitForRateBoost) {
    List<LongNumberFormatter.Piece> grouped =
        groupLongNumbers || slowDownNumbers
            ? LongNumberFormatter.format(text, itemPauseMs, groupLongNumbers, slowDownNumbers)
            : Collections.singletonList(new LongNumberFormatter.Piece(text, 0, 0, false));
    List<LongNumberFormatter.Piece> result = new ArrayList<>(grouped.size());
    for (int i = 0; i < grouped.size(); i++) {
      LongNumberFormatter.Piece piece = grouped.get(i);
      int piecePause = i == 0 ? incomingPauseMs : piece.getPauseBeforeMs();
      CharSequence pieceText = piece.getText();
      boolean isNumber = piece.isNumber();
      if (splitPhrases || (splitForRateBoost && pieceText.length() > SpeechChunker.MAX_CHUNK)) {
        List<Integer> starts = SpeechChunker.chunkStarts(pieceText, locale);
        for (int j = 0; j < starts.size(); j++) {
          int start = starts.get(j);
          int end = j == starts.size() - 1 ? pieceText.length() : starts.get(j + 1);
          result.add(
              new LongNumberFormatter.Piece(
                  pieceText.subSequence(start, end),
                  piece.getOriginalOffset() + start,
                  j == 0 ? piecePause : 0,
                  isNumber));
        }
      } else {
        result.add(
            new LongNumberFormatter.Piece(pieceText, piece.getOriginalOffset(), piecePause, isNumber));
      }
    }
    return result;
  }

  private static PreparedPiece preparePiece(
      Bundle baseBundle,
      LongNumberFormatter.Piece piece,
      boolean lowLatencyActive,
      float activeRateBoost,
      int reductionPercent) {
    Bundle pieceBundle = withPauseParam(baseBundle, piece.getPauseBeforeMs());
    float pieceSonicSpeed = activeRateBoost;
    if (piece.isNumber() && reductionPercent > 0) {
      float baseRate = intParam(baseBundle, SpeechParam.RATE, 100) / 100f;
      LongNumberFormatter.EffectiveSpeed speed =
          LongNumberFormatter.resolveSpeed(
              baseRate, lowLatencyActive ? activeRateBoost : 1f, reductionPercent);
      pieceBundle = new Bundle(pieceBundle);
      pieceBundle.putInt(SpeechParam.RATE, Math.max(10, Math.round(speed.getTtsRate() * 100f)));
      pieceSonicSpeed = lowLatencyActive ? speed.getSonicSpeed() : 1f;
    }
    return new PreparedPiece(pieceBundle, pieceSonicSpeed);
  }

  private void clearPendingChunks() {
    synchronized (pendingChunkLock) {
      chunkGeneration++;
      pendingChunks.clear();
    }
  }

  private void dropPendingChunksFor(String utteranceId) {
    synchronized (pendingChunkLock) {
      pendingChunks.removeIf(queued -> utteranceId.equals(queued.utteranceId()));
    }
  }

  private void submitNextPipelinedChunk(String utteranceId) {
    final QueuedChunk next;
    synchronized (pendingChunkLock) {
      QueuedChunk found = null;
      var iterator = pendingChunks.iterator();
      while (iterator.hasNext()) {
        QueuedChunk candidate = iterator.next();
        if (utteranceId.equals(candidate.utteranceId())) {
          iterator.remove();
          found = candidate;
          break;
        }
      }
      next = found;
    }
    if (next == null) {
      return;
    }
    mHandler.post(
        () -> {
          synchronized (pendingChunkLock) {
            if (next.generation() != chunkGeneration) {
              return;
            }
          }
          if (tts == null) {
            dropPendingChunksFor(next.utteranceId());
            return;
          }
          speechChunks.put(
              next.chunkId(),
              new SpeechChunk(next.utteranceId(), next.offset(), next.first(), next.last()));
          int result =
              ttsSpeak(
                  next.text(),
                  QUEUE_ADD,
                  next.bundle(),
                  next.chunkId(),
                  next.sonicSpeed(),
                  /* targetLocale= */ null);
          if (result != TextToSpeech.SUCCESS) {
            speechChunks.remove(next.chunkId());
            dropPendingChunksFor(next.utteranceId());
            String highestId = null;
            int highestIndex = -1;
            String prefix = next.utteranceId() + CHUNK_ID_SEPARATOR;
            for (String id : speechChunks.keySet()) {
              if (!id.startsWith(prefix)) {
                continue;
              }
              try {
                int index = Integer.parseInt(id.substring(prefix.length()));
                if (index > highestIndex) {
                  highestIndex = index;
                  highestId = id;
                }
              } catch (NumberFormatException ignored) {
                // Skip non-numeric suffixes.
              }
            }
            if (highestId != null) {
              SpeechChunk existing = speechChunks.get(highestId);
              if (existing != null) {
                speechChunks.put(
                    highestId,
                    new SpeechChunk(existing.utteranceId(), existing.offset(), existing.first(), true));
              }
            } else {
              utteranceProgressCallback.onDone(next.utteranceId());
            }
          }
        });
  }

  /**
   * Speaks long text as pieces of a sentence or phrase, so a later utterance can interrupt it
   * quickly. See {@link SpeechChunker}. When rate boost is active, long text is always chunked so
   * every piece uses fast file synthesis instead of 1x real-time silent playback.
   */
  private int speakInChunks(
      CharSequence text,
      int queueMode,
      Bundle bundle,
      String utteranceId,
      Locale locale,
      @Nullable Locale requestedLocale) {
    int incomingPauseMs = clampUtterancePauseMs(intParam(bundle, SpeechParam.PAUSE_BEFORE_MS, 0));
    Locale resolvedLocale = locale == null ? Locale.getDefault() : locale;
    boolean splitPhrases = utteranceId != null && speaksInPhrases();
    boolean splitForRateBoost = utteranceId != null && isRateBoostActive();
    boolean slowDownNumbers = numberRateReductionPercent > 0;
    boolean lowLatencyActive = lowLatencyPlayer() != null;
    float activeRateBoost = rateBoostMultiplier;
    int reductionPercent = numberRateReductionPercent;
    List<LongNumberFormatter.Piece> pieces =
        utteranceId == null
            ? Collections.singletonList(
                new LongNumberFormatter.Piece(text, 0, incomingPauseMs, false))
            : buildSpeechPieces(
                text,
                resolvedLocale,
                incomingPauseMs,
                itemPauseMs,
                groupLongNumbers,
                slowDownNumbers,
                splitPhrases,
                splitForRateBoost);
    if (queueMode != QUEUE_ADD) {
      clearPendingChunks();
    }
    if (pieces.size() <= 1) {
      LongNumberFormatter.Piece only = pieces.get(0);
      PreparedPiece prepared =
          preparePiece(bundle, only, lowLatencyActive, activeRateBoost, reductionPercent);
      if (utteranceId != null) {
        progressEstimator.onQueued(utteranceId, only.getText(), requestRate, ttsEngine);
      }
      return ttsSpeak(
          only.getText(),
          queueMode,
          prepared.bundle(),
          utteranceId,
          prepared.sonicSpeed(),
          requestedLocale);
    }
    long gen;
    synchronized (pendingChunkLock) {
      gen = chunkGeneration;
    }
    boolean pipeline = lowLatencyActive && pieces.size() > PIPELINED_CHUNKS_IN_FLIGHT;
    int initialCount =
        pipeline ? Math.min(PIPELINED_CHUNKS_IN_FLIGHT, pieces.size()) : pieces.size();
    for (int i = 0; i < initialCount; i++) {
      LongNumberFormatter.Piece piece = pieces.get(i);
      PreparedPiece prepared =
          preparePiece(bundle, piece, lowLatencyActive, activeRateBoost, reductionPercent);
      boolean last = i == pieces.size() - 1;
      String chunkId = utteranceId + CHUNK_ID_SEPARATOR + i;
      speechChunks.put(
          chunkId, new SpeechChunk(utteranceId, piece.getOriginalOffset(), i == 0, last));
      int result =
          ttsSpeak(
              piece.getText(),
              i == 0 ? queueMode : QUEUE_ADD,
              prepared.bundle(),
              chunkId,
              prepared.sonicSpeed(),
              requestedLocale);
      if (result != TextToSpeech.SUCCESS) {
        speechChunks.remove(chunkId);
        if (i == 0) {
          return result;
        }
        String previousId = utteranceId + CHUNK_ID_SEPARATOR + (i - 1);
        SpeechChunk previous = speechChunks.get(previousId);
        if (previous != null) {
          speechChunks.put(
              previousId, new SpeechChunk(utteranceId, previous.offset(), previous.first(), true));
        }
        return TextToSpeech.SUCCESS;
      }
    }
    if (pipeline) {
      synchronized (pendingChunkLock) {
        if (gen == chunkGeneration) {
          int lastEnqueued = -1;
          for (int i = initialCount; i < pieces.size(); i++) {
            if (pendingChunks.size() >= MAX_PENDING_CHUNKS) {
              break;
            }
            LongNumberFormatter.Piece piece = pieces.get(i);
            PreparedPiece prepared =
                preparePiece(bundle, piece, lowLatencyActive, activeRateBoost, reductionPercent);
            String chunkId = utteranceId + CHUNK_ID_SEPARATOR + i;
            pendingChunks.addLast(
                new QueuedChunk(
                    gen,
                    utteranceId,
                    chunkId,
                    piece.getText(),
                    prepared.bundle(),
                    piece.getOriginalOffset(),
                    /* first= */ false,
                    /* last= */ i == pieces.size() - 1,
                    prepared.sonicSpeed()));
            lastEnqueued = i;
          }
          if (lastEnqueued < pieces.size() - 1) {
            if (lastEnqueued >= initialCount) {
              QueuedChunk tail = pendingChunks.removeLast();
              pendingChunks.addLast(
                  new QueuedChunk(
                      tail.generation(),
                      tail.utteranceId(),
                      tail.chunkId(),
                      tail.text(),
                      tail.bundle(),
                      tail.offset(),
                      tail.first(),
                      /* last= */ true,
                      tail.sonicSpeed()));
            } else {
              String previousId = utteranceId + CHUNK_ID_SEPARATOR + (initialCount - 1);
              SpeechChunk previous = speechChunks.get(previousId);
              if (previous != null) {
                speechChunks.put(
                    previousId,
                    new SpeechChunk(utteranceId, previous.offset(), previous.first(), true));
              }
            }
          }
        }
      }
    }
    LogUtils.d(
        TAG, "speakInChunks: %s in %d pieces (pipeline=%b)", utteranceId, pieces.size(), pipeline);
    return TextToSpeech.SUCCESS;
  }

  /**
   * Speaks text with the engine, through {@link LowLatencyAudio} if the setting is on and it can.
   * Then the engine synthesizes the speech and Backtalk plays it, so that it reaches the speaker
   * sooner than the engine's own playback.
   */
  private int ttsSpeak(
      CharSequence text, int queueMode, Bundle bundle, @Nullable String utteranceId) {
    return ttsSpeak(
        text, queueMode, bundle, utteranceId, rateBoostMultiplier, /* targetLocale= */ null);
  }

  private int ttsSpeak(
      CharSequence text,
      int queueMode,
      Bundle bundle,
      @Nullable String utteranceId,
      float sonicSpeed,
      @Nullable Locale targetLocale) {
    final TextToSpeech engine = tts;
    final String enginePkg = ttsEngine;
    if (engine == null) {
      return TextToSpeech.ERROR;
    }
    int pauseBeforeMs = clampUtterancePauseMs(intParam(bundle, SpeechParam.PAUSE_BEFORE_MS, 0));
    Bundle engineBundle = withoutPauseParam(bundle);
    @Nullable LowLatencyAudio player = lowLatencyPlayer();
    final boolean useLowLatency = player != null && utteranceId != null && !TextUtils.isEmpty(text);
    final LowLatencyAudio.@Nullable SpeechStream stream;
    if (useLowLatency) {
      if (queueMode != QUEUE_ADD) {
        LowLatencyAudio.stopAllStreams();
      }
      stream =
          player.openStream(
              utteranceId,
              floatParam(engineBundle, SpeechParam.VOLUME, 1f),
              floatParam(engineBundle, Engine.KEY_PARAM_PAN, 0f),
              equalizerValues,
              hasLetterOrDigit(text),
              lowLatencyListener,
              pauseBeforeMs,
              sonicSpeed);
      lowLatencyStreams.put(utteranceId, stream);
      lowLatencyRequests.put(utteranceId, Pair.create(text, engineBundle));
      if (lowLatencyStreams.size() > MAX_LOW_LATENCY_STREAMS) {
        lowLatencyStreams
            .entrySet()
            .removeIf(
                entry -> {
                  if (!entry.getValue().isFinished()) {
                    return false;
                  }
                  lowLatencyRequests.remove(entry.getKey());
                  return true;
                });
      }
    } else {
      stream = null;
    }
    final boolean synthesizeToFileMode = useLowLatency && text.length() <= MAX_UNPLAYED_CHARS;
    final boolean expectUnplayed = synthesizeToFileMode && hasLetterOrDigit(text);
    if (expectUnplayed) {
      unplayedByEngine.add(utteranceId);
    }
    final Bundle bundleCopy = new Bundle(engineBundle);
    final boolean isFlush = queueMode != QUEUE_ADD;
    final long watchGeneration =
        isFlush
            ? engineHangTracker.advanceGenerationAndClearPending()
            : engineHangTracker.currentGeneration();
    if (isFlush) {
      mHandler.removeCallbacks(checkEngineHang);
    }
    final AtomicBoolean settled = new AtomicBoolean(false);
    Runnable onDropped =
        utteranceId == null
            ? null
            : () -> {
              if (!settled.compareAndSet(false, true)) {
                return;
              }
              cleanupDispatchedUtterance(utteranceId, stream);
              utteranceProgressCallback.onStop(utteranceId, /* interrupted= */ true);
            };
    // Do not auto-switch or restart the engine on Binder hang; just report this utterance failed.
    Runnable onTimeout =
        () -> {
          if (!settled.compareAndSet(false, true)) {
            return;
          }
          if (utteranceId != null) {
            cleanupDispatchedUtterance(utteranceId, stream);
            mHandler.removeCallbacks(checkEngineHang);
            utteranceProgressCallback.onError(utteranceId);
          }
        };
    boolean queued =
        binderDispatcher.enqueue(
            /* flushable= */ true,
            isFlush,
            utteranceId,
            synthesizeToFileMode ? "synthesizeToFile" : "speak",
            () ->
                executeTtsSpeakOnWorker(
                    engine,
                    enginePkg,
                    text,
                    queueMode,
                    bundleCopy,
                    utteranceId,
                    pauseBeforeMs,
                    targetLocale,
                    useLowLatency,
                    synthesizeToFileMode,
                    expectUnplayed,
                    stream,
                    watchGeneration,
                    settled),
            onDropped,
            onTimeout);
    return queued ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
  }

  private void cleanupDispatchedUtterance(
      String utteranceId, LowLatencyAudio.@Nullable SpeechStream stream) {
    if (stream != null) {
      stream.discard();
    }
    lowLatencyStreams.remove(utteranceId);
    lowLatencyRequests.remove(utteranceId);
    unplayedByEngine.remove(utteranceId);
    engineHangTracker.removeUtterance(utteranceId);
  }

  private void executeTtsSpeakOnWorker(
      TextToSpeech engine,
      @Nullable String enginePkg,
      CharSequence text,
      int queueMode,
      Bundle engineBundle,
      @Nullable String utteranceId,
      int pauseBeforeMs,
      @Nullable Locale targetLocale,
      boolean useLowLatency,
      boolean synthesizeToFileMode,
      boolean expectUnplayed,
      LowLatencyAudio.@Nullable SpeechStream stream,
      long watchGeneration,
      AtomicBoolean settled) {
    if (settled.get()) {
      return;
    }
    if (engine != tts) {
      if (utteranceId != null) {
        cleanupDispatchedUtterance(utteranceId, stream);
      }
      return;
    }
    if (targetLocale != null) {
      setTtsLocaleOnWorker(engine, targetLocale);
      if (settled.get()) {
        return;
      }
    }
    int result;
    try {
      if (!useLowLatency) {
        if (BuildVersionUtils.isM()) {
          engine.speak("", TextToSpeech.QUEUE_FLUSH, null, null);
          if (settled.get()) {
            return;
          }
        }
        if (pauseBeforeMs > 0 && utteranceId != null && !TextUtils.isEmpty(text)) {
          engine.playSilentUtterance(
              pauseBeforeMs, queueMode, SILENCE_UTTERANCE_ID_PREFIX + utteranceId);
          if (settled.get()) {
            return;
          }
          result = engine.speak(text, QUEUE_ADD, engineBundle, utteranceId);
        } else {
          result = engine.speak(text, queueMode, engineBundle, utteranceId);
        }
      } else if (synthesizeToFileMode) {
        Bundle unplayed = new Bundle(engineBundle);
        unplayed.putFloat(SpeechParam.VOLUME, 1f);
        unplayed.putFloat(Engine.KEY_PARAM_PAN, 0f);
        if (queueMode != QUEUE_ADD) {
          engine.stop();
          if (settled.get()) {
            return;
          }
        }
        result = engine.synthesizeToFile(text, unplayed, DISCARDED_AUDIO, utteranceId);
        if (settled.get()) {
          return;
        }
        if (result != TextToSpeech.SUCCESS) {
          if (expectUnplayed && utteranceId != null) {
            unplayedByEngine.remove(utteranceId);
          }
          if (utteranceId != null) {
            cleanupDispatchedUtterance(utteranceId, stream);
          }
          if (pauseBeforeMs > 0 && utteranceId != null) {
            engine.playSilentUtterance(
                pauseBeforeMs, queueMode, SILENCE_UTTERANCE_ID_PREFIX + utteranceId);
            if (settled.get()) {
              return;
            }
            result = engine.speak(text, QUEUE_ADD, engineBundle, utteranceId);
          } else {
            result = engine.speak(text, queueMode, engineBundle, utteranceId);
          }
        }
      } else {
        Bundle silent = new Bundle(engineBundle);
        silent.putFloat(SpeechParam.VOLUME, 0f);
        result = engine.speak(text, queueMode, silent, utteranceId);
        if (settled.get()) {
          return;
        }
        if (result != TextToSpeech.SUCCESS) {
          if (utteranceId != null) {
            cleanupDispatchedUtterance(utteranceId, stream);
          }
          if (pauseBeforeMs > 0 && utteranceId != null) {
            engine.playSilentUtterance(
                pauseBeforeMs, queueMode, SILENCE_UTTERANCE_ID_PREFIX + utteranceId);
            if (settled.get()) {
              return;
            }
            result = engine.speak(text, QUEUE_ADD, engineBundle, utteranceId);
          } else {
            result = engine.speak(text, queueMode, engineBundle, utteranceId);
          }
        }
      }
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "TTS speak call failed for %s: %s", utteranceId, e);
      result = TextToSpeech.ERROR;
    }
    final int finalResult = result;
    mHandler.post(
        () -> {
          if (!settled.compareAndSet(false, true)) {
            return;
          }
          if (engine != tts) {
            if (utteranceId != null) {
              cleanupDispatchedUtterance(utteranceId, stream);
            }
            return;
          }
          if (finalResult == TextToSpeech.SUCCESS) {
            if (useLowLatency) {
              watchForEngineHang(queueMode, utteranceId, watchGeneration);
            }
            return;
          }
          if (utteranceId != null) {
            cleanupDispatchedUtterance(utteranceId, stream);
          }
          allowDeviceSleep();
          if (finalResult == TextToSpeech.ERROR && enginePkg != null) {
            attemptTtsFailover(enginePkg);
          }
          if (utteranceId != null) {
            mHandler.onUtteranceCompleted(utteranceId, /* success= */ false);
          }
        });
  }

  private static Bundle withPauseParam(Bundle bundle, int pauseMs) {
    int clamped = clampUtterancePauseMs(pauseMs);
    if (clamped <= 0) {
      return withoutPauseParam(bundle);
    }
    Bundle copy = new Bundle(bundle);
    copy.putInt(SpeechParam.PAUSE_BEFORE_MS, clamped);
    return copy;
  }

  private static Bundle withoutPauseParam(Bundle bundle) {
    if (!bundle.containsKey(SpeechParam.PAUSE_BEFORE_MS)) {
      return bundle;
    }
    Bundle copy = new Bundle(bundle);
    copy.remove(SpeechParam.PAUSE_BEFORE_MS);
    return copy;
  }

  private static int intParam(Bundle bundle, String key, int defaultValue) {
    Object value = bundle.get(key);
    if (value instanceof Number number) {
      return number.intValue();
    }
    if (value instanceof String string) {
      try {
        return Integer.parseInt(string);
      } catch (NumberFormatException e) {
        return defaultValue;
      }
    }
    return defaultValue;
  }

  public static int clampPauseMs(int pauseMs) {
    return Math.max(ITEM_PAUSE_MS_MIN, Math.min(ITEM_PAUSE_MS_MAX, pauseMs));
  }

  private static int clampUtterancePauseMs(int pauseMs) {
    return Math.max(ITEM_PAUSE_MS_MIN, Math.min(MAX_INTERNAL_PAUSE_MS, pauseMs));
  }

  /** Whether {@code text} has a letter or a digit. */
  private static boolean hasLetterOrDigit(CharSequence text) {
    for (int i = 0; i < text.length(); i++) {
      if (Character.isLetterOrDigit(text.charAt(i))) {
        return true;
      }
    }
    return false;
  }

  /** Whether a phone or voice call has the audio mode. */
  private boolean inCall() {
    int mode = AudioModes.current(audioManager);
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION;
  }

  /**
   * Notes the time if the audio mode changed since it was last seen. A change that happened while
   * Backtalk wasn't looking counts from now.
   */
  private void checkAudioMode() {
    int mode = AudioModes.current(audioManager);
    if (mode != lastAudioMode) {
      boolean callEnded =
          (lastAudioMode == AudioManager.MODE_IN_CALL
                  || lastAudioMode == AudioManager.MODE_IN_COMMUNICATION)
              && mode == AudioManager.MODE_NORMAL;
      lastAudioMode = mode;
      // From Android 12, the player follows mode changes itself.
      if (callEnded && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
        LowLatencyAudio.remakeTracks();
      }
      audioModeChangedAt = SystemClock.uptimeMillis();
    }
  }

  /** Whether the audio mode changed less than {@link #AUDIO_MODE_SETTLE_MS} ago. */
  private boolean audioModeSettling() {
    checkAudioMode();
    long changedAt = audioModeChangedAt;
    return changedAt != 0 && SystemClock.uptimeMillis() - changedAt < AUDIO_MODE_SETTLE_MS;
  }

  /** The player for speech, or null if speech should play the usual way. */
  private @Nullable LowLatencyAudio lowLatencyPlayer() {
    if (!lowLatencyAudio
        || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R
        || (ttsEngine != null && enginesWithoutFileAudio.contains(ttsEngine))) {
      return null;
    }
    return LowLatencyAudio.get(context, speechAttributes());
  }

  private AudioAttributes speechAttributes() {
    return new AudioAttributes.Builder()
        .setUsage(speechUsage(context))
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build();
  }

  /** Reads a number parameter, which can be a float or a string. */
  private static float floatParam(Bundle bundle, String key, float defaultValue) {
    Object value = bundle.get(key);
    if (value instanceof Number number) {
      return number.floatValue();
    }
    if (value instanceof String string) {
      try {
        return Float.parseFloat(string);
      } catch (NumberFormatException e) {
        return defaultValue;
      }
    }
    return defaultValue;
  }

  /**
   * Holds the low-latency speech playing now, and returns whether there was any. Speech that is
   * held already stays held.
   */
  private boolean holdLowLatencySpeech() {
    if (heldUtteranceId != null) {
      return true;
    }
    if (!lowLatencyAudio || (lowLatencyStreams.isEmpty() && lowLatencyRequests.isEmpty())) {
      return false;
    }
    // Whichever player has the speech, since the player for speech changes with the speech volume
    // setting. Got without making a player.
    @Nullable LowLatencyAudio player = null;
    @Nullable String head = null;
    for (LowLatencyAudio candidate : LowLatencyAudio.players()) {
      head = candidate.hold();
      if (head != null) {
        player = candidate;
        break;
      }
    }
    if (player == null || head == null) {
      return false;
    }
    heldPlayer = player;
    heldSinceMs = SystemClock.uptimeMillis();
    heldUtteranceId = parentUtteranceId(head);
    mHandler.removeCallbacks(dropHeldSpeech);
    mHandler.postDelayed(dropHeldSpeech, HELD_SPEECH_TIMEOUT_MS);
    LogUtils.d(TAG, "Holding speech of %s", heldUtteranceId);
    return true;
  }

  /**
   * Keeps held speech held until speech resumes, for the pause gesture, and returns whether there is
   * any.
   */
  public boolean keepHeldSpeech() {
    mHandler.removeCallbacks(dropHeldSpeech);
    return heldUtteranceId != null;
  }

  /**
   * Carries on held speech from exactly where it stopped, if {@code utteranceId} is the held
   * utterance and {@code text} is the rest of its text, as Backtalk resumes it. Returns whether it
   * did.
   */
  private boolean resumeHeldSpeech(@Nullable String utteranceId, CharSequence text) {
    @Nullable String held = heldUtteranceId;
    @Nullable CharSequence fullText = held == null ? null : utteranceTexts.get(held);
    if (held == null
        || !held.equals(utteranceId)
        || fullText == null
        || !fullText.toString().endsWith(text.toString())) {
      return false;
    }
    int offset = fullText.length() - text.length();
    // Word positions are reported from the start of the rest of the text, which Backtalk now holds.
    // Pieces are already moved by the offset of any earlier resume.
    @Nullable Integer earlier = resumeOffsets.put(held, offset);
    int moved = offset - (earlier == null ? 0 : earlier);
    for (Map.Entry<String, SpeechChunk> entry : speechChunks.entrySet()) {
      SpeechChunk chunk = entry.getValue();
      if (held.equals(chunk.utteranceId())) {
        entry.setValue(
            new SpeechChunk(held, chunk.offset() - moved, chunk.first(), chunk.last()));
      }
    }
    synchronized (pendingChunkLock) {
      if (!pendingChunks.isEmpty()) {
        int count = pendingChunks.size();
        for (int i = 0; i < count; i++) {
          QueuedChunk queued = pendingChunks.removeFirst();
          if (held.equals(queued.utteranceId())) {
            pendingChunks.addLast(
                new QueuedChunk(
                    queued.generation(),
                    queued.utteranceId(),
                    queued.chunkId(),
                    queued.text(),
                    queued.bundle(),
                    queued.offset() - moved,
                    queued.first(),
                    queued.last(),
                    queued.sonicSpeed()));
          } else {
            pendingChunks.addLast(queued);
          }
        }
      }
    }
    // The pause is not speaking time, for the speed learned from this utterance.
    progressEstimator.onPaused(held, SystemClock.uptimeMillis() - heldSinceMs);
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    @Nullable LowLatencyAudio player = heldPlayer;
    heldPlayer = null;
    if (player != null) {
      player.resume();
    }
    LogUtils.d(TAG, "Resuming held speech of %s from %d", held, offset);
    return true;
  }

  /** Drops held speech, and stops the engine making the rest of it. */
  private void dropHeldSpeech() {
    mHandler.removeCallbacks(dropHeldSpeech);
    if (heldUtteranceId == null) {
      return;
    }
    LogUtils.d(TAG, "Dropping held speech of %s", heldUtteranceId);
    heldUtteranceId = null;
    @Nullable LowLatencyAudio player = heldPlayer;
    heldPlayer = null;
    if (player != null) {
      // Stopping its streams ends the hold, even if the player for speech has changed since.
      player.stopStreams();
    }
    stopLowLatencySpeech();
    stopEngineAsync("dropHeldSpeech");
  }

  private void stopEngineAsync(String opName) {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return;
    }
    engineHangTracker.advanceGenerationAndClearPending();
    mHandler.removeCallbacks(checkEngineHang);
    enqueueBinderCommand(
        opName,
        /* isFlush= */ true,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            engine.stop();
          } catch (RuntimeException e) {
            // Engine may have stopped.
          }
        });
  }

  private static String parentUtteranceId(String utteranceId) {
    int separator = utteranceId.indexOf(CHUNK_ID_SEPARATOR);
    return separator < 0 ? utteranceId : utteranceId.substring(0, separator);
  }

  /**
   * Speaks the usual way from now on, rather than through {@link LowLatencyAudio}, until the
   * setting is read again.
   */
  public void speakWithoutLowLatencyAudio() {
    if (lowLatencyAudio) {
      lowLatencyAudio = false;
      applyAudioAttributes();
      turnOffLowLatencyAudio();
    }
  }

  /** Stops the speech playing through {@link LowLatencyAudio}. */
  private void stopLowLatencySpeech() {
    clearPendingChunks();
    // Speech the engine has finished making may still be playing, until it reports finishing.
    // Every player, since the player for speech changes with the speech volume setting.
    if (!lowLatencyStreams.isEmpty() || !lowLatencyRequests.isEmpty()) {
      LowLatencyAudio.stopAllStreams();
    }
  }

  /**
   * Stops low-latency speech and frees the players, for when the setting is turned off. Speech
   * playing reports that it stopped. Its streams stay in {@link #lowLatencyStreams}, finished, so
   * that the engine's own callbacks for it are ignored rather than reported a second time.
   */
  private void turnOffLowLatencyAudio() {
    clearPendingChunks();
    dropHeldSpeech();
    mHandler.removeCallbacks(checkEngineHang);
    engineHangTracker.resetAll();
    boolean speaking = !lowLatencyStreams.isEmpty();
    LowLatencyAudio.shutdownAll();
    if (speaking && tts != null) {
      stopEngineAsync("turnOffLowLatencyAudio");
    }
  }

  /**
   * Stops all low-latency speech and frees the players, for when the engine goes away. Speech that
   * was waiting on the engine must not block the next.
   */
  private void releaseLowLatencyAudio() {
    clearPendingChunks();
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    heldPlayer = null;
    lowLatencyStreams.clear();
    lowLatencyRequests.clear();
    unplayedByEngine.clear();
    respokenUtterances.clear();
    stalledInEngine.clear();
    stalledEnds.clear();
    mHandler.removeCallbacks(checkEngineHang);
    engineHangTracker.resetAll();
    LowLatencyAudio.shutdownAll();
  }

  /** How many utterances in a row have ended without the engine giving them audio. */
  private int noAudioInARow = 0;

  /** How many utterances in a row without audio mean that the engine plays its own audio. */
  private static final int NO_AUDIO_IN_A_ROW_LIMIT = 3;

  /** Reports the progress of low-latency speech as it plays, as the engine would. */
  private final LowLatencyAudio.StreamListener lowLatencyListener =
      new LowLatencyAudio.StreamListener() {
        @Override
        public void onStarted(String id) {
          noAudioInARow = 0;
          utteranceProgressCallback.onStart(id);
        }

        @Override
        public void onRange(String id, int start, int end) {
          // Pieces of a split utterance have their starts moved instead.
          @Nullable Integer offset = id.contains(CHUNK_ID_SEPARATOR) ? null : resumeOffsets.get(id);
          if (offset != null) {
            start -= offset;
            end -= offset;
            if (end < 0) {
              return;
            }
          }
          utteranceProgressCallback.onRangeStart(id, start, end, /* frame= */ 0);
        }

        @Override
        public void onFinished(String id, boolean completed) {
          lowLatencyRequests.remove(id);
          unplayedByEngine.remove(id);
          if (completed) {
            utteranceProgressCallback.onDone(id);
          } else {
            utteranceProgressCallback.onStop(id, /* interrupted= */ true);
          }
        }

        @Override
        public void onSilent(String id) {
          // The engine applied the zero volume to its audio itself. Say it the usual way, and
          // speak the usual way with this engine from now on.
          mHandler.post(
              () -> {
                LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(id);
                speakAgainWithoutLowLatency(id, stream, /* engineAtFault= */ true);
              });
        }

        @Override
        public void onHoldFull(String id) {
          // The pause went on too long to keep all the speech. Resuming says it the usual way.
          mHandler.post(FailoverTextToSpeech.this::dropHeldSpeech);
        }

        @Override
        public void onStalled(String id) {
          mHandler.post(() -> onLowLatencyStalled(id));
        }

        @Override
        public void onEngineQuiet(String id) {
          // Any call to the engine unfreezes a frozen engine process, which then goes on making
          // the speech. The answer isn't needed.
          mHandler.post(FailoverTextToSpeech.this::askEngineIfSpeaking);
        }

        @Override
        public void onPlayedByEngine(String id) {
          // It was heard, so it is not said again. This engine speaks the usual way from now on,
          // which also applies the equalizer if the engine passes the audio session on.
          noAudioInARow = 0;
          lowLatencyRequests.remove(id);
          unplayedByEngine.remove(id);
          stopUsingLowLatencyAudio("it plays its own audio");
          utteranceProgressCallback.onDone(id);
        }

        @Override
        public void onPlayerFailed(String id) {
          // Say it the usual way. The player is not used again until it is made again, but the
          // engine is not at fault, so a new player may use low latency with it.
          mHandler.post(
              () ->
                  speakAgainWithoutLowLatency(id, /* stream= */ null, /* engineAtFault= */ false));
        }

        @Override
        public void onNoAudio(String id) {
          // The engine may play its own audio rather than give it to Backtalk, so it was heard
          // already. But an utterance with nothing to say, such as a pause, has no audio either, so
          // only several in a row mean that the engine plays its own. Then speak the usual way
          // with this engine from now on.
          noAudioInARow++;
          if (noAudioInARow >= NO_AUDIO_IN_A_ROW_LIMIT) {
            stopUsingLowLatencyAudio("no audio " + noAudioInARow + " times in a row");
          }
          if (unplayedByEngine.remove(id)) {
            // The engine made it without playing it, so nothing was heard: say it the usual way.
            mHandler.post(
                () ->
                    speakAgainWithoutLowLatency(
                        id, /* stream= */ null, /* engineAtFault= */ false));
            return;
          }
          lowLatencyRequests.remove(id);
          utteranceProgressCallback.onDone(id);
        }
      };

  /**
   * Starts waiting for the engine to respond to {@code utteranceId}, if the engine has nothing else
   * to do first, so it should respond at once.
   */
  private void watchForEngineHang(int queueMode, @Nullable String utteranceId, long watchGeneration) {
    if (utteranceId == null || !lowLatencyAudio) {
      return;
    }
    long delayMs =
        engineHangTracker.onSpeechAccepted(
            queueMode, utteranceId, watchGeneration, SystemClock.uptimeMillis());
    if (delayMs >= 0) {
      mHandler.removeCallbacks(checkEngineHang);
      mHandler.postDelayed(checkEngineHang, delayMs);
    }
  }

  /** Probes whether the engine is speaking, idle, or timed out while the device is busy. */
  private ProbeState probeEngineState() {
    @Nullable Future<Boolean> probe = askEngineIfSpeaking();
    if (probe == null) {
      return ProbeState.IDLE;
    }
    try {
      return probe.get(ENGINE_PROBE_WAIT_MS, TimeUnit.MILLISECONDS)
          ? ProbeState.SPEAKING
          : ProbeState.IDLE;
    } catch (TimeoutException e) {
      LogUtils.w(
          TAG,
          "TTS engine %s didn't say in %d ms whether it is speaking",
          ttsEngine,
          ENGINE_PROBE_WAIT_MS);
      return ProbeState.TIMED_OUT;
    } catch (ExecutionException | CancellationException e) {
      return ProbeState.IDLE;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return ProbeState.TIMED_OUT;
    }
  }

  private boolean isEngineSpeaking() {
    return probeEngineState() == ProbeState.SPEAKING;
  }

  /** The last question to {@link #engineProbeTts} of whether it is speaking. Main thread only. */
  private @Nullable Future<Boolean> engineProbe;

  private @Nullable TextToSpeech engineProbeTts;

  /**
   * Asks the engine in use on another thread whether it is speaking, unless an earlier question to
   * it is still unanswered, and returns the answer to come. Returns null with no engine, or when
   * other engines hold up every thread. Called on the main thread.
   */
  private @Nullable Future<Boolean> askEngineIfSpeaking() {
    final @Nullable TextToSpeech engine = tts;
    if (engine == null) {
      return null;
    }
    @Nullable Future<Boolean> probe = engineProbe;
    if (probe != null && !probe.isDone() && engineProbeTts == engine) {
      return probe;
    }
    try {
      probe =
          ENGINE_PROBE.submit(
              () -> {
                try {
                  return engine.isSpeaking();
                } catch (Throwable t) {
                  return false;
                }
              });
    } catch (RejectedExecutionException e) {
      return null;
    }
    engineProbe = probe;
    engineProbeTts = engine;
    return probe;
  }

  /** Notes that the engine said something about {@code utteranceId}, so it is not hung. */
  private void engineResponded(String utteranceId, boolean finished) {
    if (engineHangTracker.onEngineResponded(utteranceId, finished)) {
      mHandler.removeCallbacks(checkEngineHang);
    }
  }

  /** Restarts or switches engines if the current engine stays silent on new speech. */
  private void checkEngineHang() {
    long since = engineHangTracker.getQuietSince();
    if (since == 0 || tts == null || !lowLatencyAudio) {
      engineHangTracker.clearQuiet();
      return;
    }
    @Nullable String hungUtteranceId = engineHangTracker.getActiveQuietUtteranceId();
    if (hungUtteranceId == null && engineHangTracker.getQuietSince() == 0) {
      return;
    }
    long quiet = SystemClock.uptimeMillis() - since;
    if (quiet < ENGINE_HANG_MS) {
      mHandler.postDelayed(checkEngineHang, ENGINE_HANG_MS - quiet);
      return;
    }
    ProbeState probeState = probeEngineState();
    if (quiet < ENGINE_BUSY_HANG_MS
        && (probeState == ProbeState.SPEAKING || probeState == ProbeState.TIMED_OUT)) {
      // Give busy engines or lagging devices longer before treating silence as a hang.
      mHandler.postDelayed(checkEngineHang, ENGINE_HANG_MS);
      return;
    }
    checkAudioMode();
    long modeChangedAt = audioModeChangedAt;
    if (quiet < ENGINE_BUSY_HANG_MS
        && (inCall()
            || audioModeSettling()
            || (modeChangedAt != 0 && modeChangedAt >= since - AUDIO_MODE_SETTLE_MS))) {
      // The audio mode changed or a call is active, so give the engine longer before failing over.
      mHandler.postDelayed(checkEngineHang, ENGINE_HANG_MS);
      return;
    }
    LogUtils.e(TAG, "TTS engine %s said nothing for %d ms, so it is hung", ttsEngine, quiet);
    engineHangTracker.resetAll();
    boolean lowLatency = hungUtteranceId != null && lowLatencyRequests.containsKey(hungUtteranceId);
    // Speech waiting on the hung engine stops, so that it holds up nothing.
    clearPendingChunks();
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    heldPlayer = null;
    lowLatencyStreams.clear();
    LowLatencyAudio.stopAllStreams();
    lowLatencyRequests.clear();
    unplayedByEngine.clear();
    respokenUtterances.clear();
    stalledInEngine.clear();
    stalledEnds.clear();
    // Restart the preferred engine first; only switch away after repeated hangs.
    attemptTtsFailover(ttsEngine);
    if (hungUtteranceId != null && !lowLatency) {
      utteranceProgressCallback.onError(hungUtteranceId);
    }
  }

  /** Speaks the usual way with the current engine from now on. */
  private void stopUsingLowLatencyAudio(String reason) {
    if (ttsEngine != null) {
      enginesWithoutFileAudio.add(ttsEngine);
    }
    // Logged at error level, so that it shows at the default log level: speech slows down from
    // here on, and the reason is needed to tell why.
    LogUtils.e(TAG, "Low-latency playback off for %s: %s", ttsEngine, reason);
  }

  /** Handles a low-latency utterance that got no audio in time. */
  private void onLowLatencyStalled(String id) {
    @Nullable Pair<StalledEnd, LowLatencyAudio.SpeechStream> ended = stalledEnds.remove(id);
    if (ended != null) {
      // The engine finished it already.
      endStalledSpeech(id, ended.second, ended.first);
      return;
    }
    LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(id);
    boolean speaking = isEngineSpeaking();
    if (stream != null && stream.wasStalledWithoutSound() && speaking) {
      // The engine is making it and may be playing it itself, so wait for it to finish.
      stalledInEngine.add(id);
      mHandler.postDelayed(() -> checkStalledInEngine(id), STALLED_CHECK_MS);
      return;
    }
    // Say it the usual way. Only an engine that is idle and still sends nothing is at fault: one
    // saying another app's speech, which shares it, or speech still ahead in its queue, just hasn't
    // come to this yet, and low latency stays on for it.
    speakAgainWithoutLowLatency(
        id, /* stream= */ null, /* engineAtFault= */ !speaking && !inCall() && !audioModeSettling());
  }

  /** Says a stalled utterance again the usual way if its engine stopped making speech. */
  private void checkStalledInEngine(String id) {
    if (!stalledInEngine.contains(id)) {
      return;
    }
    if (isEngineSpeaking()) {
      mHandler.postDelayed(() -> checkStalledInEngine(id), STALLED_CHECK_MS);
      return;
    }
    stalledInEngine.remove(id);
    speakAgainWithoutLowLatency(
        id, /* stream= */ null, /* engineAtFault= */ !inCall() && !audioModeSettling());
  }

  /**
   * Called on any thread when the engine ends a low-latency utterance that got no audio in time
   * after it started.
   */
  private void onStalledSpeechEnded(
      String id, LowLatencyAudio.SpeechStream stream, StalledEnd end) {
    mHandler.post(
        () -> {
          if (stalledInEngine.remove(id)) {
            endStalledSpeech(id, stream, end);
          } else {
            // Before the stall was handled.
            stalledEnds.put(id, Pair.create(end, stream));
          }
        });
  }

  /** Reports how the engine ended a stalled utterance, or says it again if nothing was heard. */
  private void endStalledSpeech(String id, LowLatencyAudio.SpeechStream stream, StalledEnd end) {
    lowLatencyStreams.remove(id);
    switch (end) {
      case DONE:
        if (stream.hadLateSound()) {
          // A slow engine, whose audio came after the stream was dropped.
          speakAgainWithoutLowLatency(id, /* stream= */ null, /* engineAtFault= */ false);
          return;
        }
        // The engine played it itself.
        lowLatencyListener.onPlayedByEngine(id);
        return;
      case STOPPED:
        lowLatencyRequests.remove(id);
        unplayedByEngine.remove(id);
        utteranceProgressCallback.onStop(id, /* interrupted= */ true);
        return;
      case FAILED:
        speakAgainWithoutLowLatency(
        id, /* stream= */ null, /* engineAtFault= */ !inCall() && !audioModeSettling());
        return;
    }
  }

  /**
   * Says a low-latency utterance that failed again the usual way. If {@code engineAtFault}, the
   * engine speaks the usual way from now on.
   */
  private void speakAgainWithoutLowLatency(
      String utteranceId, LowLatencyAudio.@Nullable SpeechStream stream, boolean engineAtFault) {
    // A stream that stalled has left its player already.
    if (stream != null) {
      stream.discard();
    }
    lowLatencyStreams.remove(utteranceId);
    if (respokenUtterances.contains(utteranceId)) {
      // Said again already, after an earlier piece of its utterance.
      return;
    }
    if (engineAtFault) {
      stopUsingLowLatencyAudio(stream == null ? "no audio in time" : "engine error");
    } else {
      LogUtils.e(TAG, "Low-latency player failed, so %s is said the usual way", utteranceId);
    }
    @Nullable Pair<CharSequence, Bundle> request = lowLatencyRequests.remove(utteranceId);
    if (request == null || tts == null) {
      utteranceProgressCallback.onError(utteranceId);
      return;
    }
    List<String> ids = new ArrayList<>();
    List<Pair<CharSequence, Bundle>> requests = new ArrayList<>();
    ids.add(utteranceId);
    requests.add(request);
    // The engine makes the later pieces of a split utterance before this piece's second try, which
    // is faster than they play, then plays the second try over them. So the later pieces that have
    // not started playing are said again the usual way too, after it.
    for (String next = nextPieceId(utteranceId); next != null; next = nextPieceId(next)) {
      LowLatencyAudio.@Nullable SpeechStream nextStream = lowLatencyStreams.get(next);
      @Nullable Pair<CharSequence, Bundle> nextRequest = lowLatencyRequests.get(next);
      if (nextStream == null || nextRequest == null || !nextStream.discardUnplayed()) {
        break;
      }
      lowLatencyStreams.remove(next);
      lowLatencyRequests.remove(next);
      unplayedByEngine.remove(next);
      ids.add(next);
      requests.add(nextRequest);
    }
    String parentId = parentUtteranceId(utteranceId);
    synchronized (pendingChunkLock) {
      var iter = pendingChunks.iterator();
      while (iter.hasNext()) {
        QueuedChunk queued = iter.next();
        if (parentId.equals(queued.utteranceId())) {
          iter.remove();
          speechChunks.put(
              queued.chunkId(),
              new SpeechChunk(
                  queued.utteranceId(), queued.offset(), queued.first(), queued.last()));
          ids.add(queued.chunkId());
          requests.add(Pair.create(queued.text(), withoutPauseParam(queued.bundle())));
        }
      }
    }
    if (ids.size() > 1) {
      LogUtils.e(
          TAG, "%d later pieces of %s are said the usual way too", ids.size() - 1, utteranceId);
    }
    respokenUtterances.addAll(ids);
    mHandler.post(
        () -> {
          if (tts == null) {
            for (String id : ids) {
              respokenUtterances.remove(id);
              utteranceProgressCallback.onError(id);
            }
            return;
          }
          final TextToSpeech engine = tts;
          boolean onlyThese = engineHangTracker.containsAllUnfinished(ids);
          if (onlyThese) {
            engineHangTracker.removeAllUtterances(ids);
          }
          enqueueBinderCommand(
              "speakAgainWithoutLowLatency",
              /* isFlush= */ onlyThese,
              () -> {
                if (engine != tts) {
                  return;
                }
                try {
                  if (onlyThese) {
                    engine.stop();
                  }
                  for (int i = 0; i < ids.size(); i++) {
                    Pair<CharSequence, Bundle> said = requests.get(i);
                    engine.speak(said.first, QUEUE_ADD, said.second, RESPOKEN_ID_PREFIX + ids.get(i));
                  }
                } catch (RuntimeException e) {
                  LogUtils.w(TAG, "Respeaking without low latency failed: %s", e);
                  mHandler.post(
                      () -> {
                        for (String id : ids) {
                          utteranceProgressCallback.onError(id);
                        }
                      });
                }
              });
        });
  }

  /**
   * Returns the ID of the piece after {@code pieceId} in its split utterance, or {@code null} if
   * {@code pieceId} is not a piece. See {@link #speakInChunks}.
   */
  @VisibleForTesting
  static @Nullable String nextPieceId(String pieceId) {
    int at = pieceId.lastIndexOf(CHUNK_ID_SEPARATOR);
    if (at < 0) {
      return null;
    }
    int indexAt = at + CHUNK_ID_SEPARATOR.length();
    try {
      return pieceId.substring(0, indexAt) + (Integer.parseInt(pieceId.substring(indexAt)) + 1);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** Whether {@code utteranceId} is the silent first try of an utterance said again. */
  private boolean isRespokenFirstTry(@Nullable String utteranceId) {
    return utteranceId != null && respokenUtterances.contains(utteranceId);
  }

  /**
   * Returns the ID to report the engine's callback for {@code utteranceId} under: the utterance's
   * own ID for its second try, said the usual way. See {@link #respokenUtterances}.
   */
  private @Nullable String reportedId(@Nullable String utteranceId, boolean finished) {
    if (utteranceId == null || !utteranceId.startsWith(RESPOKEN_ID_PREFIX)) {
      return utteranceId;
    }
    String original = utteranceId.substring(RESPOKEN_ID_PREFIX.length());
    if (finished) {
      respokenUtterances.remove(original);
    }
    return original;
  }

  /**
   * Sends the engine's callbacks for low-latency utterances to their streams, and the rest to
   * {@link #utteranceProgressCallback}.
   */
  private final UtteranceProgressListener lowLatencyRouter =
      new UtteranceProgressListener() {
        @Override
        public void onStart(String utteranceId) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.engineStarted();
          } else {
            utteranceProgressCallback.onStart(reported);
          }
        }

        @Override
        public void onBeginSynthesis(
            String utteranceId, int sampleRateInHz, int audioFormat, int channelCount) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.begin(sampleRateInHz, audioFormat, channelCount);
          } else {
            utteranceProgressCallback.onBeginSynthesis(
                reported, sampleRateInHz, audioFormat, channelCount);
          }
        }

        @Override
        public void onAudioAvailable(String utteranceId, byte[] audio) {
          if (utteranceId == null || audio == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.write(audio);
          }
          utteranceProgressCallback.onAudioAvailable(reported, audio);
        }

        @Override
        public void onRangeStart(String utteranceId, int start, int end, int frame) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ false);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ false);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null) {
            stream.range(start, end, frame);
          } else {
            utteranceProgressCallback.onRangeStart(reported, start, end, frame);
          }
        }

        @Override
        public void onDone(String utteranceId) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null && stream.wasStalledWithoutSound()) {
            // Kept in lowLatencyStreams until the stall is handled.
            onStalledSpeechEnded(utteranceId, stream, StalledEnd.DONE);
            return;
          }
          stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            stream.end();
          } else {
            utteranceProgressCallback.onDone(reported);
          }
        }

        @Override
        public void onStop(String utteranceId, boolean interrupted) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null && stream.wasStalledWithoutSound()) {
            // Kept in lowLatencyStreams until the stall is handled.
            onStalledSpeechEnded(utteranceId, stream, StalledEnd.STOPPED);
            return;
          }
          stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            stream.stop();
          } else {
            utteranceProgressCallback.onStop(reported, interrupted);
          }
        }

        @Override
        public void onError(String utteranceId) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null && stream.wasStalledWithoutSound()) {
            // Kept in lowLatencyStreams until the stall is handled.
            onStalledSpeechEnded(utteranceId, stream, StalledEnd.FAILED);
            return;
          }
          stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            // Not for speech that was stopped already, and reported so.
            if (!stream.isFinished()) {
              speakAgainWithoutLowLatency(
                  utteranceId, stream, /* engineAtFault= */ !inCall() && !audioModeSettling());
            }
          } else {
            utteranceProgressCallback.onError(reported);
          }
        }

        @Override
        public void onError(String utteranceId, int errorCode) {
          if (utteranceId == null) {
            return;
          }
          engineResponded(utteranceId, /* finished= */ true);
          if (isRespokenFirstTry(utteranceId)) {
            return;
          }
          String reported = reportedId(utteranceId, /* finished= */ true);
          LowLatencyAudio.@Nullable SpeechStream stream = lowLatencyStreams.get(utteranceId);
          if (stream != null && stream.wasStalledWithoutSound()) {
            // Kept in lowLatencyStreams until the stall is handled.
            onStalledSpeechEnded(utteranceId, stream, StalledEnd.FAILED);
            return;
          }
          stream = lowLatencyStreams.remove(utteranceId);
          if (stream != null) {
            // Not for speech that was stopped already, and reported so.
            if (!stream.isFinished()) {
              speakAgainWithoutLowLatency(
                  utteranceId, stream, /* engineAtFault= */ !inCall() && !audioModeSettling());
            }
          } else {
            utteranceProgressCallback.onError(reported, errorCode);
          }
        }
      };

  /**
   * Returns the piece for a split utterance's progress callback, or {@code null} if {@code
   * utteranceId} is not a piece. A piece of an utterance that already ended, by a stop or an error
   * on another piece, returns a piece with a {@code null} utterance ID, and its callback is dropped.
   */
  private @Nullable SpeechChunk toOriginal(@Nullable String utteranceId) {
    if (utteranceId == null || !utteranceId.contains(CHUNK_ID_SEPARATOR)) {
      return null;
    }
    SpeechChunk chunk = speechChunks.get(utteranceId);
    return chunk != null ? chunk : new SpeechChunk(null, 0, false, false);
  }

  /** Forgets every piece of {@code utteranceId}, once it has ended. */
  private void forgetChunks(String utteranceId) {
    dropPendingChunksFor(utteranceId);
    String prefix = utteranceId + CHUNK_ID_SEPARATOR;
    speechChunks.keySet().removeIf(id -> id.startsWith(prefix));
  }

  private void notifyInterruptedForSuspendQueue() {
    List<SpeakRequest> suspendQueueCopy = new ArrayList<>(suspendQueue);
    suspendQueue.clear();
    LogUtils.d(TAG, "notifyInterruptedForSuspendQueue suspendQueueCopy = %s", suspendQueueCopy);
    suspendQueueCopy.forEach(
        speakRequest -> utteranceProgressCallback.onStop(speakRequest.utteranceId, true));
  }

  /**
   * Flushes the TextToSpeech queue for fast speech queueing on Android M. Handled on the Binder
   * worker for async calls.
   */
  private void ensureQueueFlush() {
    // Handled inside executeTtsSpeakOnWorker / flushEngineAsync off the main thread.
  }

  /**
   * Stops starting another engine if {@code engine} is the one in use, such as when switching to a
   * profile with another engine and back before it has started. Otherwise that engine would take
   * over once it started.
   */
  private void cancelEngineSwitchAwayFrom(@Nullable String engine) {
    if (tempTts == null || engine == null || !engine.equals(ttsEngine)
        || engine.equals(tempTtsEngine)) {
      return;
    }
    LogUtils.i(TAG, "Not switching to TTS engine %s, staying with %s", tempTtsEngine, engine);
    TextToSpeechUtils.attemptTtsShutdown(tempTts);
    tempTts = null;
    tempTtsEngine = null;
    // Its start-up callback is ignored.
    tempTtsGeneration++;
  }

  /**
   * Try to switch the TTS engine.
   *
   * @param engine The package name of the desired TTS engine
   */
  private void setTtsEngine(String engine, boolean resetFailures) {
    if (resetFailures) {
      ttsFailures = 0;
    }

    TextToSpeechUtils.attemptTtsShutdown(tempTts);

    LogUtils.logWithLimit(
        TAG, Log.INFO, ttsFailures, MAX_LOG_MESSAGES, "Switching to TTS engine: %s", engine);

    final int generation = ++tempTtsGeneration;
    tempTtsEngine = engine;
    tempTtsForVoiceProfile = switchingForVoiceProfile;
    tempTtsForSettingsProfile = switchingForSettingsProfile;
    if (switchingForVoiceProfile) {
      voiceProfileEngineWaitEnd = SystemClock.uptimeMillis() + MAX_VOICE_PROFILE_ENGINE_WAIT_MS;
    }
    try {
      tempTts =
          new TextToSpeech(context, status -> mHandler.onTtsInitialized(status, generation), engine);
    } catch (RuntimeException e) {
      LogUtils.e(TAG, "Cannot start TTS engine %s: %s", engine, e);
      tempTts = null;
      mHandler.onTtsInitialized(TextToSpeech.ERROR, generation);
    }
  }

  /**
   * Assumes the current engine has failed and attempts to start the next available engine.
   *
   * @param failedEngine The package name of the engine to switch from.
   */
  private void attemptTtsFailover(String failedEngine) {
    LogUtils.logWithLimit(
        TAG,
        Log.ERROR,
        ttsFailures,
        MAX_LOG_MESSAGES,
        "Attempting TTS failover from %s",
        failedEngine);

    ttsFailures++;

    // If there is only one installed engine, or if the current engine
    // hasn't failed enough times, just restart the current engine.
    if ((installedTtsEngines.size() <= 1) || (ttsFailures < MAX_TTS_FAILURES)) {
      setTtsEngine(failedEngine, false);
      return;
    }

    // Move the engine to the back of the list.
    if (failedEngine != null) {
      installedTtsEngines.remove(failedEngine);
      installedTtsEngines.addLast(failedEngine);
    }

    // Try to use the first available TTS engine.
    final String nextEngine = installedTtsEngines.getFirst();

    setTtsEngine(nextEngine, true);
  }

  /**
   * Handles TTS engine initialization.
   *
   * @param status The status returned by the TTS engine.
   */
  @SuppressWarnings("deprecation")
  private void handleTtsInitialized(int status, int generation) {
    if (generation != tempTtsGeneration) {
      LogUtils.v(TAG, "Ignoring init of an abandoned TTS engine");
      return;
    }
    if (tempTts == null) {
      LogUtils.e(TAG, "Attempted to initialize TTS more than once!");
      return;
    }

    final TextToSpeech tempTts = this.tempTts;
    final String tempTtsEngine = this.tempTtsEngine;

    this.tempTts = null;
    this.tempTtsEngine = null;

    if (status != TextToSpeech.SUCCESS) {
      synchronized (ttsLock) {
        cachedTtsLocale = null;
        unsupportedLocales.clear();
        engineVoices = null;
        missingVoice = null;
      }
      attemptTtsFailover(tempTtsEngine);
      return;
    }

    useEngine(
        tempTts, tempTtsEngine, tempTtsForVoiceProfile, tempTtsForSettingsProfile, /* voices= */ null);
  }

  /**
   * Makes a started engine the one in use.
   *
   * @param engine its package, or null to ask the engine
   * @param forVoiceProfile whether it is for a change of voice profile
   * @param voices its voices if already listed, or null
   */
  @SuppressWarnings("deprecation")
  private void useEngine(
      TextToSpeech newTts,
      @Nullable String engine,
      boolean forVoiceProfile,
      boolean forSettingsProfile,
      @Nullable Set<Voice> voices) {
    final Set<Voice> oldVoices;
    synchronized (ttsLock) {
      oldVoices = engineVoices;
      cachedTtsLocale = null;
      unsupportedLocales.clear();
      // An engine kept started may have another language set.
      mLastUtteranceLocale = null;
      engineVoices = voices;
      missingVoice = null;
      clearUnsetProfileVoice();
    }

    final boolean isSwitchingEngines = (tts != null);

    if (isSwitchingEngines) {
      if (ttsEngine != null && !ttsEngine.equals(engine)) {
        previousEngine = ttsEngine;
      }
      retireEngine(tts, ttsEngine, oldVoices, engine);
    }
    // Speech from an engine that is gone never finishes, so it must not hold up the new engine's.
    mHandler.removeCallbacks(dropHeldSpeech);
    heldUtteranceId = null;
    heldPlayer = null;
    lowLatencyStreams.clear();
    lowLatencyRequests.clear();
    unplayedByEngine.clear();
    respokenUtterances.clear();
    LowLatencyAudio.stopAllStreams();
    mHandler.removeCallbacks(checkEngineHang);
    engineHangTracker.resetAll();

    tts = newTts;
    cachedTtsVoice = null;
    tts.setOnUtteranceProgressListener(lowLatencyRouter);

    if (engine == null) {
      ttsEngine = TextToSpeechCompatUtils.getCurrentEngine(tts);
    } else {
      ttsEngine = engine;
    }

    updateDefaultLocale();

    applyAudioAttributes();

    LogUtils.i(TAG, "Switched to TTS engine: %s", engine);

    engineForVoiceProfile = forVoiceProfile;
    engineForSettingsProfile = forSettingsProfile;
    for (FailoverTtsListener mListener : listeners) {
      mListener.onTtsInitialized(isSwitchingEngines, engine);
    }
    updateWarmEngines();
  }

  /**
   * Adds a speech to the speech cache.
   *
   * @param text the text to be spoken
   * @param pitch the pitch of the utterance
   * @param rate the speech rate of the utterance
   * @param resultNotifier the callback to notify whether the speech cache is loaded or failed.
   * @param eventId the event id triggering this action, used for logging
   */
  void addSpeech(
      CharSequence text,
      LoadSpeechResultNotifier resultNotifier,
      float pitch,
      float rate,
      @Nullable EventId eventId) {
    if (!isReady()) {
      LogUtils.e(TAG, "addSpeech TTS is not ready: text=" + text);
      resultNotifier.onFinished(
          new SpeechInfo(text, /* utteranceId= */ null, /* locale= */ null, pitch, rate), false);
      return;
    }
    if (speechCacheManager == null) {
      return;
    }
    if (usableSpeechCache() == null) {
      // Nothing is cached while a voice profile is in use or the equalizer is set. Reported as a
      // failure, as when the engine isn't ready, so that it's cached again once the cache is used.
      resultNotifier.onFinished(
          new SpeechInfo(text, /* utteranceId= */ null, /* locale= */ null, pitch, rate), false);
      return;
    }
    Locale locale = null;
    if (text instanceof Spannable spannable) {
      TtsSpan[] ttsSpans = spannable.getSpans(0, text.length(), TtsSpan.class);
      if (ttsSpans.length > 0) {
        resultNotifier.onFinished(null, false);
        return;
      }
      LocaleSpan[] spans = spannable.getSpans(0, text.length(), LocaleSpan.class);
      if (spans.length > 1) {
        return;
      }
      if (spans.length == 1) {
        locale = localeToSpeak(spans[0].getLocale());
      }
    }
    if (locale == null) {
      locale = getUsedLocale();
    }

    Bundle bundle = new Bundle();
    float effectiveRate = rate * defaultRate;
    float effectivePitch = pitch * defaultPitch;
    bundle.putInt(FailoverTextToSpeech.SpeechParam.PITCH, (int) (effectivePitch * 100));
    bundle.putInt(FailoverTextToSpeech.SpeechParam.RATE, (int) (effectiveRate * 100));
    bundle.putFloat(FailoverTextToSpeech.SpeechParam.VOLUME, 1.0f);
    speechCacheManager.addSpeechCache(this, text, locale, resultNotifier, bundle, ttsEngine);
  }

  /**
   * Method that's called by TTS whenever an utterance starts.
   *
   * @param utteranceId The utteranceId from the onUtteranceStarted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param delay The time in milliseconds elapsed between {@link
   *     UtteranceProgressListener#onStart(String)} invoked and the callback dispatched by {@link
   *     SpeechHandler}.
   */
  private void handleUtteranceStarted(String utteranceId, long delay) {
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceStarted(utteranceId, delay);
    }
  }

  /**
   * Method that's called by TTS to update the range of utterance being spoken.
   *
   * @param utteranceId The utteranceId from the onUtteranceStarted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param start The start index of the range in the utterance text.
   * @param end The end index of the range in the utterance text.
   */
  private void handleUtteranceRangeStarted(String utteranceId, int start, int end) {
    @Nullable TtsSpanText flattened = flattenedTexts.get(utteranceId);
    if (flattened != null) {
      int originalStart = flattened.toOriginal(start);
      end = end > start ? flattened.toOriginal(end - 1) + 1 : originalStart;
      start = originalStart;
    }
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceRangeStarted(utteranceId, start, end);
    }
  }

  /**
   * Method that's called by TTS whenever an utterance is completed. Do common tasks and execute any
   * UtteranceCompleteActions associate with this utterance index (or an earlier index, in case one
   * was accidentally dropped).
   *
   * @param utteranceId The utteranceId from the onUtteranceCompleted callback - we expect this to
   *     consist of UTTERANCE_ID_PREFIX followed by the utterance index.
   * @param success {@code true} if the utterance was spoken successfully.
   */
  private void handleUtteranceCompleted(String utteranceId, boolean success) {
    if (success) {
      ttsFailures = 0;
    }
    allowDeviceSleep(utteranceId);
    flattenedTexts.remove(utteranceId);
    for (FailoverTtsListener mListener : listeners) {
      mListener.onUtteranceCompleted(utteranceId, success);
    }
  }

  /**
   * Handles media state changes.
   *
   * @param action The current media state.
   */
  private void handleMediaStateChanged(String action) {
    if (Intent.ACTION_MEDIA_UNMOUNTED.equals(action)) {
      if (!TextUtils.equals(systemTtsEngine, ttsEngine)) {
        // Temporarily switch to the system TTS engine.
        LogUtils.v(TAG, "Saw media unmount");
        setTtsEngine(systemTtsEngine, true);
      }
    }

    if (Intent.ACTION_MEDIA_MOUNTED.equals(action)) {
      final String targetEngine = getTargetEngine();
      if (!TextUtils.equals(targetEngine, ttsEngine)) {
        // Try to switch back to the preferred or default engine.
        LogUtils.v(TAG, "Saw media mount");
        setTtsEngine(targetEngine, true);
      }
    }
  }

  private void applyAudioAttributes() {
    final TextToSpeech engine = tts;
    if (engine == null) {
      return;
    }
    int usage = speechUsage(context);
    boolean fast =
        lowLatencyAudio && playbackMode(context, usage) == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
    AudioAttributes attributes =
        CapturePolicy.applyTo(
                new AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setFlags(fast ? AudioAttributes.FLAG_LOW_LATENCY : 0),
                SharedPreferencesUtils.getSharedPreferences(context))
            .build();
    enqueueBinderCommand(
        "setAudioAttributes",
        /* isFlush= */ false,
        () -> {
          if (engine != tts) {
            return;
          }
          try {
            engine.setAudioAttributes(attributes);
          } catch (RuntimeException e) {
            LogUtils.w(TAG, "setAudioAttributes failed: %s", e);
          }
        });
  }

  private @Nullable String getTargetEngine() {
    VoiceProfile profile = VoiceProfiles.active();
    return engineToUse(profile != null ? profile.engine() : preferredTtsEngine);
  }

  /** Returns {@code preferred} if it is installed, otherwise the system's default engine. */
  private @Nullable String engineToUse(@Nullable String preferred) {
    return (preferred != null && installedTtsEngines.contains(preferred))
        ? preferred
        : defaultTtsEngine;
  }

  /**
   * Returns the engines to keep started: those of the voice profiles with {@link
   * VoiceProfiles#KEEP_STARTED} on, and the engine used before the one in use, if keeping it is on,
   * the screen is on, and a voice profile or Karsa default uses it.
   */
  private Set<String> voiceProfileEngines() {
    Set<String> targets = new HashSet<>();
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    List<String> ids = VoiceProfiles.ids(prefs);
    for (String id : ids) {
      if (VoiceProfiles.keepsEngineStarted(prefs, id)) {
        String engine = engineToUse(VoiceProfiles.read(prefs, id).engine());
        if (engine != null) {
          targets.add(engine);
        }
      }
    }
    if (!keepPreviousEngine || !screenOn || previousEngine == null || ids.isEmpty()) {
      return targets;
    }
    boolean used = previousEngine.equals(engineToUse(preferredTtsEngine));
    for (String id : ids) {
      used |= previousEngine.equals(engineToUse(VoiceProfiles.read(prefs, id).engine()));
    }
    if (used) {
      targets.add(previousEngine);
    }
    return targets;
  }

  /**
   * Starts the engine of {@link #voiceProfileEngines} unless it is the one in use, and shuts down
   * the others kept started.
   */
  private void updateWarmEngines() {
    if (tts == null) {
      // The first engine starts on its own.
      return;
    }
    Set<String> targets = voiceProfileEngines();
    targets.remove(ttsEngine);
    targets.remove(tempTtsEngine);
    for (String engine : new ArrayList<>(warmEngines.keySet())) {
      if (!targets.contains(engine)) {
        dropWarmEngine(engine);
      } else if (warmEnginesReady.contains(engine) && !isConnected(warmEngines.get(engine))) {
        // Started again below.
        LogUtils.w(TAG, "TTS engine for voice profiles stopped: %s", engine);
        dropWarmEngine(engine);
      }
    }
    for (String engine : targets) {
      if (!warmEngines.containsKey(engine)) {
        LogUtils.i(TAG, "Starting TTS engine for voice profiles: %s", engine);
        TextToSpeech[] started = new TextToSpeech[1];
        try {
          started[0] =
              new TextToSpeech(
                  context,
                  status -> mHandler.post(() -> handleWarmEngineStarted(engine, started[0], status)),
                  engine);
          warmEngines.put(engine, started[0]);
        } catch (RuntimeException e) {
          LogUtils.w(TAG, "Could not warm TTS engine %s: %s", engine, e);
        }
      }
    }
  }

  private void dropWarmEngine(String engine) {
    TextToSpeechUtils.attemptTtsShutdown(warmEngines.remove(engine));
    warmEnginesReady.remove(engine);
    warmEngineVoices.remove(engine);
  }

  /**
   * Whether {@code engine} is still connected. Runs via {@link #ENGINE_PROBE} with a bounded wait
   * so a stalled warm engine cannot block the main thread.
   */
  private static boolean isConnected(TextToSpeech engine) {
    if (engine == null) {
      return false;
    }
    try {
      Future<Boolean> probe =
          ENGINE_PROBE.submit(
              () -> {
                try {
                  return engine.stop() == TextToSpeech.SUCCESS;
                } catch (Throwable t) {
                  return false;
                }
              });
      return probe.get(ENGINE_PROBE_WAIT_MS, TimeUnit.MILLISECONDS);
    } catch (TimeoutException
        | ExecutionException
        | CancellationException
        | RejectedExecutionException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private void handleWarmEngineStarted(String engine, TextToSpeech started, int status) {
    if (warmEngines.get(engine) != started) {
      // It was shut down, or replaced, before it started.
      return;
    }
    if (status != TextToSpeech.SUCCESS) {
      LogUtils.w(TAG, "TTS engine for voice profiles failed to start: %s", engine);
      warmEngines.remove(engine);
      TextToSpeechUtils.attemptTtsShutdown(started);
      return;
    }
    warmEnginesReady.add(engine);
    try {
      ENGINE_PROBE.execute(
          () -> {
            try {
              Set<Voice> voices = started.getVoices();
              if (voices != null) {
                mHandler.post(
                    () -> {
                      if (warmEngines.get(engine) == started) {
                        warmEngineVoices.put(engine, voices);
                      }
                    });
              }
            } catch (Throwable ignored) {
              // Listed again when the engine is used.
            }
          });
    } catch (RejectedExecutionException ignored) {
      // Listed again when the engine is used.
    }
  }

  /**
   * Moves to {@code engine} at once if it is kept started.
   *
   * @return whether it was
   */
  private boolean useWarmEngine(String engine) {
    if (tts == null || !warmEnginesReady.contains(engine)) {
      return false;
    }
    if (!isConnected(warmEngines.get(engine))) {
      // Started as usual instead, with speech waiting for it.
      LogUtils.w(TAG, "TTS engine for voice profiles stopped: %s", engine);
      dropWarmEngine(engine);
      return false;
    }
    TextToSpeech warm = warmEngines.remove(engine);
    warmEnginesReady.remove(engine);
    Set<Voice> voices = warmEngineVoices.remove(engine);
    if (tempTts != null) {
      // Another engine starting is no longer wanted.
      TextToSpeechUtils.attemptTtsShutdown(tempTts);
      tempTts = null;
      tempTtsEngine = null;
      tempTtsGeneration++;
    }
    ttsFailures = 0;
    LogUtils.i(TAG, "Using started TTS engine: %s", engine);
    useEngine(warm, engine, switchingForVoiceProfile, switchingForSettingsProfile, voices);
    return true;
  }

  /**
   * Shuts down an engine no longer in use, or keeps it started if a voice profile or Karsa
   * default uses it.
   */
  private void retireEngine(
      TextToSpeech retired,
      @Nullable String engine,
      @Nullable Set<Voice> voices,
      @Nullable String newEngine) {
    if (engine == null
        || engine.equals(newEngine)
        || warmEngines.containsKey(engine)
        || !voiceProfileEngines().contains(engine)) {
      TextToSpeechUtils.attemptTtsShutdown(retired);
      return;
    }
    try {
      // Reports on speech it was making would be taken for the new engine's.
      retired.setOnUtteranceProgressListener(null);
    } catch (RuntimeException e) {
      TextToSpeechUtils.attemptTtsShutdown(retired);
      return;
    }
    enqueueBinderCommand(
        "retireEngine.stop",
        /* isFlush= */ false,
        () -> {
          try {
            retired.stop();
          } catch (RuntimeException e) {
            LogUtils.w(TAG, "Failed stopping retired TTS engine: %s", e);
          }
        });
    warmEngines.put(engine, retired);
    warmEnginesReady.add(engine);
    warmEngineVoices.put(engine, voices);
  }

  /**
   * Whether speech should wait for an engine being started for a change of voice profile, so that
   * it is said in the profile's voice.
   */
  public boolean isStartingVoiceProfileEngine() {
    return tempTts != null
        && tempTtsForVoiceProfile
        && SystemClock.uptimeMillis() < voiceProfileEngineWaitEnd;
  }

  /** How long speech can still wait for the engine of a change of voice profile, in ms. */
  public long voiceProfileEngineWaitLeft() {
    return Math.max(0, voiceProfileEngineWaitEnd - SystemClock.uptimeMillis());
  }

  /** Whether the engine in use was started for a change of voice profile. */
  public boolean isEngineForVoiceProfile() {
    return engineForVoiceProfile;
  }

  /** Whether the engine in use was started for settings written by a settings profile. */
  public boolean isEngineForSettingsProfile() {
    return engineForSettingsProfile;
  }

  /** Sets what tells whether the settings being written now are a settings profile's. */
  public static void setSettingsProfileWriting(BooleanSupplier writing) {
    settingsProfileWriting = writing;
  }

  public void updateDefaultEngine() {
    final ContentResolver resolver = context.getContentResolver();

    // Always refresh the list of available engines, since the user may have
    // installed a new TTS and then switched to it.
    installedTtsEngines.clear();
    systemTtsEngine =
        TextToSpeechUtils.reloadInstalledTtsEngines(
            context.getPackageManager(), installedTtsEngines);

    // This may be null if the user hasn't specified an engine.
    defaultTtsEngine = Secure.getString(resolver, Secure.TTS_DEFAULT_SYNTH);

    switchToTargetEngine();
    // Engines installed by other apps aren't listed until the user unlocks the device after it
    // starts, so the engines kept started can only be started once they are.
    updateWarmEngines();
  }

  /** Switches engines when the target engine changes and it's not the current engine. */
  private void switchToTargetEngine() {
    final String targetEngine = getTargetEngine();
    if (targetEngine != null && targetEngine.equals(tempTtsEngine)) {
      return;
    }
    if (ttsEngine == null || !ttsEngine.equals(targetEngine)) {
      if (installedTtsEngines.contains(targetEngine)) {
        if (!useWarmEngine(targetEngine)) {
          setTtsEngine(targetEngine, true);
        }
      } else if (!installedTtsEngines.isEmpty()) {
        // We'll take whatever TTS we can get.
        setTtsEngine(installedTtsEngines.getFirst(), true);
      }
    }
  }

  /**
   * Loads the default pitch adjustment from {@link Secure#TTS_DEFAULT_PITCH}. This will take effect
   * during the next call to {@link #trySpeak}.
   */
  private void updateDefaultPitch() {
    defaultPitch = (Secure.getInt(resolver, Secure.TTS_DEFAULT_PITCH, 100) / 100.0f);
    for (FailoverTtsListener listener : listeners) {
      listener.onDefaultPitchChanged(defaultPitch);
    }
  }

  /**
   * Loads the default rate adjustment from {@link Secure#TTS_DEFAULT_RATE}. This will take effect
   * during the next call to {@link #trySpeak}.
   */
  private void updateDefaultRate() {
    defaultRate = (Secure.getInt(resolver, Secure.TTS_DEFAULT_RATE, 100) / 100.0f);
    for (FailoverTtsListener listener : listeners) {
      listener.onDefaultRateChanged(defaultRate);
    }
  }

  /** Preferred locale for fallback language. */
  private static final Locale PREFERRED_FALLBACK_LOCALE = Locale.US;

  /** The system's default locale. */
  private Locale mSystemLocale = Locale.getDefault();

  /**
   * The current engine's default locale. This will be {@code null} if the user never specified a
   * preference.
   */
  private @Nullable Locale mDefaultLocale = null;

  /**
   * The locale specified by the last utterance with {@link #speak(CharSequence, Locale, float,
   * float, HashMap, int, float, boolean, boolean)}.
   */
  private @Nullable Locale mLastUtteranceLocale = null;

  // TODO: Replace it with cachedTtsLocale.
  /**
   * Keep the recently in used locale by TTS. Querying current TTS' language is time-consuming, we
   * use this cache variable to save time.
   */
  private volatile @Nullable Locale localeInUse = null;

  /**
   * Caches the locale previously set using {@link TextToSpeech#setLanguage(Locale)}. Since setting
   * the language on a `TextToSpeech` instance can be a time-consuming operation, this cache helps
   * to avoid redundant calls and improve performance.
   */
  private @Nullable Locale cachedTtsLocale;

  /**
   * Locales the engine rejected, with the uptime when it did, so that text marked with a language
   * the engine doesn't have doesn't call {@link TextToSpeech#setLanguage(Locale)} again for each
   * utterance. Cleared with {@link #cachedTtsLocale}; an entry is tried again after {@link
   * #UNSUPPORTED_LOCALE_RETRY_MS}. Guarded by {@code ttsLock}.
   */
  private final Map<Locale, Long> unsupportedLocales = new HashMap<>();

  private static final long UNSUPPORTED_LOCALE_RETRY_MS = 60_000;

  /**
   * Ensures a supported TTS locale asynchronously without blocking the main thread on Binder calls.
   */
  private @Nullable Locale ensureSupportedLocale() {
    VoiceProfile profile = VoiceProfiles.active();
    if (profile != null) {
      return attemptSetProfileVoice(profile);
    }
    final TextToSpeech engine = tts;
    final String enginePkg = ttsEngine;
    final @Nullable Locale defaultLocale = mDefaultLocale;
    final Locale systemLocale = mSystemLocale;
    if (engine == null) {
      return null;
    }
    final Locale target = defaultLocale != null ? defaultLocale : systemLocale;
    final boolean checkGoogleFallback =
        Objects.equals(enginePkg, PACKAGE_GOOGLE_TTS) && defaultLocale == null;
    mLastUtteranceLocale = null;
    enqueueBinderCommand(
        "ensureSupportedLocale",
        /* isFlush= */ false,
        () -> {
          if (engine != tts) {
            return;
          }
          if (checkGoogleFallback && needsFallbackLocaleOnWorker(engine, systemLocale)) {
            final Locale fallbackLocale = getBestAvailableLocaleOnWorker(engine, systemLocale);
            if (fallbackLocale != null) {
              int status = setTtsLocaleOnWorker(engine, fallbackLocale);
              if (!isNotAvailableStatus(status)) {
                localeInUse = fallbackLocale;
              }
            }
            return;
          }
          int status = setTtsLocaleOnWorker(engine, target);
          if (!isNotAvailableStatus(status)) {
            localeInUse = target;
            LogUtils.i(TAG, "Restored TTS locale to %s", target);
          } else {
            LogUtils.e(TAG, "Failed to restore TTS locale to %s", target);
          }
        });
    return target;
  }

  private boolean needsFallbackLocaleOnWorker(TextToSpeech engine, Locale systemLocale) {
    try {
      final Set<String> features = engine.getFeatures(systemLocale);
      return !(((features != null) && features.contains(Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS))
          || !isNotAvailableStatus(engine.isLanguageAvailable(systemLocale)));
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "needsFallbackLocale failed: %s", e);
      return false;
    }
  }

  private @Nullable Locale attemptSetLanguage(@Nullable Locale locale) {
    if (locale == null) {
      LogUtils.w(TAG, "Cannot set null locale.");
      return null;
    }
    final TextToSpeech engine = tts;
    if (engine == null) {
      LogUtils.e(TAG, "mTts null when setting locale.");
      return null;
    }
    enqueueBinderCommand(
        "setLanguage",
        /* isFlush= */ false,
        () -> {
          if (engine == tts) {
            setTtsLocaleOnWorker(engine, locale);
          }
        });
    return locale;
  }

  /**
   * Synthesizes the speech to file with the given locale. If the locale is not set, then it will be
   * {@link #cachedTtsLocale}, the current locale used in {@link TextToSpeech}.
   */
  @WorkerThread
  protected boolean synthesizeToFile(
      final CharSequence text,
      @Nullable Locale textLocale,
      final Bundle params,
      final File file,
      final String utteranceId) {
    final TextToSpeech engine = getEngineInstance();
    if (!isReady() || engine == null) {
      return false;
    }
    if (textLocale != null) {
      int status = setTtsLocaleOnWorker(engine, textLocale);
      if (isNotAvailableStatus(status)) {
        return false;
      }
      mLastUtteranceLocale = textLocale;
    }
    return engine.synthesizeToFile(text, params, file, utteranceId) == TextToSpeech.SUCCESS;
  }

  private int setTtsLocaleOnWorker(TextToSpeech engine, Locale locale) {
    synchronized (ttsLock) {
      if (cachedTtsLocale != null && cachedTtsLocale.equals(locale)) {
        return LANG_AVAILABLE;
      }
      Long rejectedAt = unsupportedLocales.get(locale);
      if (rejectedAt != null
          && SystemClock.uptimeMillis() - rejectedAt < UNSUPPORTED_LOCALE_RETRY_MS) {
        return TextToSpeech.LANG_NOT_SUPPORTED;
      }
    }
    int status;
    try {
      status = engine.setLanguage(locale);
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "setLanguage failed for %s: %s", locale, e);
      return TextToSpeech.LANG_NOT_SUPPORTED;
    }
    LogUtils.d(TAG, "set ttsLocale: %s with status %s", locale, status);
    synchronized (ttsLock) {
      if (engine != tts) {
        return status;
      }
      if (isNotAvailableStatus(status)) {
        unsupportedLocales.put(locale, SystemClock.uptimeMillis());
      } else {
        unsupportedLocales.remove(locale);
        cachedTtsLocale = locale;
      }
    }
    return status;
  }

  /** Dumps the important variables for debugging. */
  public void dump(Logger dumpLogger) {
    dumpLogger.log(" cachedTtsLocale=%s", getUsedLocale());
    dumpLogger.log(" mDefaultLocale=%s", toLanguageTag(mDefaultLocale));
    dumpLogger.log(" mSystemLocale=%s", toLanguageTag(mSystemLocale));
    dumpLogger.log(" mLastUtteranceLocale=%s", toLanguageTag(mLastUtteranceLocale));
    dumpLogger.log(" getVoice=%s", getTtsVoice());
    if (speechCacheManager != null) {
      speechCacheManager.dumpCachedSpeechInfo(dumpLogger);
    }
  }

  private String toLanguageTag(@Nullable Locale locale) {
    return locale != null ? locale.toLanguageTag() : "null";
  }

  private @Nullable Voice getTtsVoice() {
    return cachedTtsVoice;
  }

  private @Nullable Locale getBestAvailableLocaleOnWorker(
      TextToSpeech engine, Locale systemLocale) {
    if (engine.isLanguageAvailable(PREFERRED_FALLBACK_LOCALE) >= 0) {
      return PREFERRED_FALLBACK_LOCALE;
    }
    Locale bestLocale = null;
    int bestScore = -1;
    for (Locale locale : Locale.getAvailableLocales()) {
      final int status = engine.isLanguageAvailable(locale);
      if (isNotAvailableStatus(status)) {
        continue;
      }
      final int score = compareLocales(systemLocale, locale);
      if (score > bestScore) {
        bestLocale = locale;
        bestScore = score;
      }
    }
    return bestLocale;
  }

  /** Handles updating the default locale. */
  private void updateDefaultLocale() {
    final String defaultLocale = TextToSpeechUtils.getDefaultLocaleForEngine(resolver, ttsEngine);
    mDefaultLocale = !TextUtils.isEmpty(defaultLocale) ? forLanguageTag(defaultLocale) : null;
    updateVoiceLanguage();

    // The default locale changed, which may mean we can restore the user's
    // preferred locale.
    localeInUse = ensureSupportedLocale();
  }

  /** Handles updating the system locale. */
  private void onConfigurationChanged(Configuration newConfig) {
    final Locale newLocale = newConfig.locale;
    if (newLocale.equals(mSystemLocale)) {
      return;
    }

    mSystemLocale = newLocale;
    updateVoiceLanguage();

    // The system locale changed, which may mean we need to override the
    // current TTS locale.
    localeInUse = ensureSupportedLocale();
  }

  /** Registers the configuration change callback. */
  private void registerGoogleTtsFixCallbacks() {
    final Uri defaultLocaleUri = Secure.getUriFor(SecureCompatUtils.TTS_DEFAULT_LOCALE);
    resolver.registerContentObserver(defaultLocaleUri, false, mLocaleObserver);
    context.registerComponentCallbacks(mComponentCallbacks);
  }

  /** Unregisters the configuration change callback. */
  private void unregisterGoogleTtsFixCallbacks() {
    resolver.unregisterContentObserver(mLocaleObserver);
    context.unregisterComponentCallbacks(mComponentCallbacks);
  }

  /**
   * Compares a locale against a primary locale. Returns higher values for closer matches. A return
   * value of 3 indicates that the locale is an exact match for the primary locale's language,
   * country, and variant.
   *
   * @param primary The primary locale for comparison.
   * @param other The other locale to compare against the primary locale.
   * @return A value indicating how well the other locale matches the primary locale. Higher is
   *     better.
   */
  private static int compareLocales(Locale primary, Locale other) {
    final String lang = primary.getLanguage();
    if ((lang == null) || !lang.equals(other.getLanguage())) {
      return 0;
    }

    final String country = primary.getCountry();
    if ((country == null) || !country.equals(other.getCountry())) {
      return 1;
    }

    final String variant = primary.getVariant();
    if ((variant == null) || !variant.equals(other.getVariant())) {
      return 2;
    }

    return 3;
  }

  /**
   * Returns {@code true} if the specified status indicates that the language is available.
   *
   * @param status A language availability code, as returned from {@link
   *     TextToSpeech#isLanguageAvailable}.
   * @return {@code true} if the status indicates that the language is available.
   */
  private static boolean isNotAvailableStatus(int status) {
    return (status != LANG_AVAILABLE)
        && (status != LANG_COUNTRY_AVAILABLE)
        && (status != LANG_COUNTRY_VAR_AVAILABLE);
  }

  private final SpeechHandler mHandler = new SpeechHandler(this);

  /** Handles changes to the default TTS engine. */
  private final ContentObserver mSynthObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultEngine();
        }
      };

  private final ContentObserver mPitchObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultPitch();
        }
      };

  private final ContentObserver mRateObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultRate();
        }
      };

  /** Callbacks used to observe changes to the TTS locale. */
  private final ContentObserver mLocaleObserver =
      new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
          updateDefaultLocale();
        }
      };

  /**
   * A callback for speech progress of {@link TextToSpeech} and {@link SpeechCacheManager}.
   *
   * <p><strong>Note: </strong> By default, the callback is invoked in TTS thread and we hand over
   * the message to handler thread for processing. In some special cases when we want to handle the
   * callback in TTS thread, call {@link #setHandleTtsCallbackInHandlerThread(boolean)}.
   */
  private class UtteranceProgressCallback extends UtteranceProgressListener {
    private @Nullable String lastUpdatedUtteranceId = null;

    private void updatePerformanceMetrics(String utteranceId, boolean localCache) {
      // Update performance for this utterance, only if we did not recently update
      // for the same utterance.
      if (utteranceId != null && !utteranceId.equals(lastUpdatedUtteranceId)) {
        Performance.getInstance().onFeedbackOutput(utteranceId, localCache);
      }
      lastUpdatedUtteranceId = utteranceId;
    }

    @Override
    public void onStart(String utteranceId) {
      if (utteranceId == null || utteranceId.startsWith(SILENCE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      progressEstimator.onStarted(utteranceId, SystemClock.uptimeMillis());
      if (utteranceId.startsWith(CACHE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        if (!chunk.first()) {
          // A later piece starting to play is progress through the utterance. Report it as a
          // range, so pausing resumes from this piece with engines that report no word ranges.
          if (shouldHandleTtsCallbackInHandlerThread) {
            mHandler.onUtteranceRangeStarted(chunk.utteranceId(), chunk.offset(), chunk.offset());
          } else {
            FailoverTextToSpeech.this.handleUtteranceRangeStarted(
                chunk.utteranceId(), chunk.offset(), chunk.offset());
          }
          return;
        }
        utteranceId = chunk.utteranceId();
      }
      Performance.getInstance().onFeedbackReady(utteranceId);
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceStarted(utteranceId);
      } else {
        FailoverTextToSpeech.this.handleUtteranceStarted(utteranceId, /* delay= */ 0);
      }
    }

    @Override
    public void onAudioAvailable(String utteranceId, byte[] audio) {
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
      }
      // onAudioAvailable() is usually called many times per utterance,
      // once for each audio chunk.
      updatePerformanceMetrics(utteranceId, /* localCache= */ false);
    }

    void onAudioCacheAvailable(String utteranceId) {
      // onAudioAvailable() is usually called many times per utterance,
      // once for each audio chunk.
      updatePerformanceMetrics(utteranceId, /* localCache= */ true);
    }

    @Override
    public void onRangeStart(String utteranceId, int start, int end, int frame) {
      progressEstimator.onRange(utteranceId);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        start += chunk.offset();
        end += chunk.offset();
      }
      Performance.getInstance().onFeedbackRangeStarted(utteranceId);
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceRangeStarted(utteranceId, start, end);
      } else {
        FailoverTextToSpeech.this.handleUtteranceRangeStarted(utteranceId, start, end);
      }
    }

    @Override
    public void onStop(String utteranceId, boolean interrupted) {
      if (utteranceId != null && utteranceId.startsWith(SILENCE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ false);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnStop(utteranceId, interrupted)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ !interrupted);
    }

    @Override
    public void onError(String utteranceId) {
      if (utteranceId != null && utteranceId.startsWith(SILENCE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ false);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        if (chunk.utteranceId() == null) {
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnError(utteranceId)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ false);
    }

    @Override
    public void onDone(String utteranceId) {
      if (utteranceId != null && utteranceId.startsWith(SILENCE_UTTERANCE_ID_PREFIX)) {
        return;
      }
      progressEstimator.onFinished(utteranceId, SystemClock.uptimeMillis(), /* completed= */ true);
      SpeechChunk chunk = toOriginal(utteranceId);
      if (chunk != null) {
        speechChunks.remove(utteranceId);
        if (chunk.utteranceId() == null) {
          return;
        }
        if (!chunk.last()) {
          submitNextPipelinedChunk(chunk.utteranceId());
          return;
        }
        utteranceId = chunk.utteranceId();
        forgetChunks(utteranceId);
      }
      if (speechCacheManager != null && speechCacheManager.handleOnDone(utteranceId)) {
        return;
      }
      reportUtteranceCompleted(utteranceId, /* success= */ true);
    }

    /**
     * Hands the end of an utterance over to the handler thread, as its start is, since the speech
     * controller starts the next utterance from it and is not safe to use from two threads.
     */
    private void reportUtteranceCompleted(String utteranceId, boolean success) {
      if (shouldHandleTtsCallbackInHandlerThread) {
        mHandler.onUtteranceCompleted(utteranceId, success);
      } else {
        handleUtteranceCompleted(utteranceId, success);
      }
    }
  }

  private final UtteranceProgressCallback utteranceProgressCallback =
      new UtteranceProgressCallback();

  /** Callbacks used to observe configuration changes. */
  private final ComponentCallbacks mComponentCallbacks =
      new ComponentCallbacks() {
        @Override
        public void onLowMemory() {
          // Do nothing.
        }

        @Override
        public void onConfigurationChanged(Configuration newConfig) {
          FailoverTextToSpeech.this.onConfigurationChanged(newConfig);
        }
      };

  /** {@link BroadcastReceiver} for detecting media mount and unmount. */
  private class MediaMountStateMonitor extends SameThreadBroadcastReceiver {
    private final IntentFilter mMediaIntentFilter;

    public MediaMountStateMonitor() {
      mMediaIntentFilter = new IntentFilter();
      mMediaIntentFilter.addAction(Intent.ACTION_MEDIA_MOUNTED);
      mMediaIntentFilter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
      mMediaIntentFilter.addDataScheme("file");
    }

    public IntentFilter getFilter() {
      return mMediaIntentFilter;
    }

    @Override
    public void onReceiveIntent(Intent intent) {
      final String action = intent.getAction();

      mHandler.onMediaStateChanged(action);
    }
  }

  /** Handler used to return to the main thread from the TTS thread. */
  private static class SpeechHandler extends WeakReferenceHandler<FailoverTextToSpeech> {
    /** Hand-off engine initialized. */
    private static final int MSG_INITIALIZED = 1;

    /** Hand-off utterance started. */
    private static final int MSG_UTTERANCE_STARTED = 2;

    /** Hand-off utterance completed. */
    private static final int MSG_UTTERANCE_COMPLETED = 3;

    /** Hand-off media state changes. */
    private static final int MSG_MEDIA_STATE_CHANGED = 4;

    /** Hand-off a range of utterance started. */
    private static final int MSG_UTTERANCE_RANGE_STARTED = 5;

    public SpeechHandler(FailoverTextToSpeech parent) {
      super(parent);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void handleMessage(Message msg, FailoverTextToSpeech parent) {
      switch (msg.what) {
        case MSG_INITIALIZED -> parent.handleTtsInitialized(msg.arg1, msg.arg2);
        case MSG_UTTERANCE_STARTED -> {
          long talkbackDelay = SystemClock.uptimeMillis() - msg.getWhen();
          parent.handleUtteranceStarted((String) msg.obj, talkbackDelay);
        }
        case MSG_UTTERANCE_COMPLETED -> {
          Pair<String, Boolean> data = (Pair<String, Boolean>) msg.obj;
          parent.handleUtteranceCompleted(
              /* utteranceId= */ data.first, /* success= */ data.second);
        }
        case MSG_MEDIA_STATE_CHANGED -> parent.handleMediaStateChanged((String) msg.obj);
        case MSG_UTTERANCE_RANGE_STARTED ->
            parent.handleUtteranceRangeStarted((String) msg.obj, msg.arg1, msg.arg2);
        default -> {}
      }
    }

    public void onTtsInitialized(int status, int generation) {
      obtainMessage(MSG_INITIALIZED, status, generation).sendToTarget();
    }

    public void onUtteranceStarted(String utteranceId) {
      obtainMessage(MSG_UTTERANCE_STARTED, utteranceId).sendToTarget();
    }

    public void onUtteranceRangeStarted(String utteranceId, int start, int end) {
      obtainMessage(MSG_UTTERANCE_RANGE_STARTED, start, end, utteranceId).sendToTarget();
    }

    public void onUtteranceCompleted(String utteranceId, boolean success) {
      obtainMessage(MSG_UTTERANCE_COMPLETED, Pair.create(utteranceId, success)).sendToTarget();
    }

    public void onMediaStateChanged(String action) {
      obtainMessage(MSG_MEDIA_STATE_CHANGED, action).sendToTarget();
    }
  }

  /** Listener for TTS events. */
  public interface FailoverTtsListener {
    /** Called after the class has initialized with a tts engine. */
    default void onTtsInitialized(boolean wasSwitchingEngines, String enginePackageName) {}

    /** Called before an utterance is sent to the TTS engine. */
    default void onBeforeUtteranceRequested(
        String utteranceId, UtteranceInfoCombo utteranceInfoCombo) {}

    /*
     * Called before an utterance starts speaking.
     */
    default void onUtteranceStarted(String utteranceId) {}

    /**
     * Called before an utterance starts speaking.
     *
     * @param delay The time (in milliseconds) elapsed between {@link
     *     UtteranceProgressListener#onStart(String)} invoked and the callback dispatched by {@link
     *     SpeechHandler}.
     */
    default void onUtteranceStarted(String utteranceId, long delay) {
      onUtteranceStarted(utteranceId);
    }

    /*
     * Called before speaking the range of an utterance.
     */
    void onUtteranceRangeStarted(String utteranceId, int start, int end);

    /*
     * Called after an utterance has completed speaking.
     */
    void onUtteranceCompleted(String utteranceId, boolean success);

    /** Called when the default pitch changes. */
    default void onDefaultPitchChanged(float pitch) {}

    /** Called when the default rate changes. */
    default void onDefaultRateChanged(float rate) {}
  }

  /** Details of the utterance that is sent to the TTS engine. */
  @AutoValue
  public abstract static class UtteranceInfoCombo {
    public abstract CharSequence text();

    public abstract @Nullable Locale locale();

    public abstract boolean isLocaleAttached();

    public abstract boolean isSeparatorInUtterance();

    public abstract boolean isAggressiveChunking();

    public abstract boolean flushGlobalTtsQueue();

    @ChangeLocaleAction
    public abstract int changeLocaleAction();

    public static Builder builder(
        CharSequence text, @Nullable Locale locale, boolean isLocaleAttached) {
      return builder(text, locale, isLocaleAttached, Performance.CHANGE_LOCALE_NONE);
    }

    public static Builder builder(
        CharSequence text,
        @Nullable Locale locale,
        boolean isLocaleAttached,
        @ChangeLocaleAction int changeLocaleAction) {
      return new AutoValue_FailoverTextToSpeech_UtteranceInfoCombo.Builder()
          .setText(text)
          .setLocale(locale)
          .setIsLocaleAttached(isLocaleAttached)
          .setIsSeparatorInUtterance(false)
          .setIsAggressiveChunking(false)
          .setFlushGlobalTtsQueue(true)
          .setChangeLocaleAction(changeLocaleAction);
    }

    /** Builders of the utterance info combo. */
    @AutoValue.Builder
    public abstract static class Builder {
      public abstract Builder setText(CharSequence text);

      public abstract Builder setLocale(@Nullable Locale locale);

      public abstract Builder setIsLocaleAttached(boolean value);

      public abstract Builder setIsSeparatorInUtterance(boolean value);

      public abstract Builder setIsAggressiveChunking(boolean value);

      public abstract Builder setFlushGlobalTtsQueue(boolean value);

      public abstract Builder setChangeLocaleAction(@ChangeLocaleAction int changeLocaleAction);

      public abstract UtteranceInfoCombo build();
    }
  }

  /** Details of the utterance that is sent to the TTS engine. */
  public record SpeakRequest(
      @Nullable Locale locale,
      CharSequence text,
      int queueMode,
      Bundle bundle,
      String utteranceId) {}

}
