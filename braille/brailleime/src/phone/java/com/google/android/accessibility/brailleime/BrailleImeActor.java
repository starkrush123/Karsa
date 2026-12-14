package com.google.android.accessibility.brailleime;

import static com.google.android.accessibility.braille.common.BrailleImeAction.ADD_NEWLINE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.ADD_SPACE_OR_NEXT_ITEM;
import static com.google.android.accessibility.braille.common.BrailleImeAction.BEGINNING_OF_PAGE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.COPY;
import static com.google.android.accessibility.braille.common.BrailleImeAction.CUT;
import static com.google.android.accessibility.braille.common.BrailleImeAction.DELETE_CHARACTER_OR_PREVIOUS_ITEM;
import static com.google.android.accessibility.braille.common.BrailleImeAction.DELETE_WORD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.END_OF_PAGE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.HELP_AND_OTHER_ACTIONS;
import static com.google.android.accessibility.braille.common.BrailleImeAction.HIDE_KEYBOARD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.MOVE_CURSOR_BACKWARD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.MOVE_CURSOR_FORWARD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.NEXT_CHARACTER;
import static com.google.android.accessibility.braille.common.BrailleImeAction.NEXT_GRANULARITY;
import static com.google.android.accessibility.braille.common.BrailleImeAction.NEXT_LINE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.NEXT_WORD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.PASTE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.PREVIOUS_CHARACTER;
import static com.google.android.accessibility.braille.common.BrailleImeAction.PREVIOUS_GRANULARITY;
import static com.google.android.accessibility.braille.common.BrailleImeAction.PREVIOUS_LINE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.PREVIOUS_WORD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_ALL;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_CURRENT_TO_END;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_CURRENT_TO_START;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_NEXT_CHARACTER;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_NEXT_LINE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_NEXT_WORD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_PREVIOUS_CHARACTER;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_PREVIOUS_LINE;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SELECT_PREVIOUS_WORD;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SUBMIT_TEXT;
import static com.google.android.accessibility.braille.common.BrailleImeAction.SWITCH_KEYBOARD;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.inputmethod.InputConnection;
import androidx.annotation.Nullable;
import com.google.android.accessibility.braille.common.BrailleCommonTalkBackSpeaker;
import com.google.android.accessibility.braille.common.BrailleCommonUtils;
import com.google.android.accessibility.braille.common.BrailleImeAction;
import com.google.android.accessibility.braille.common.FeedbackManager;
import com.google.android.accessibility.braille.common.ImeConnection;
import com.google.android.accessibility.braille.common.translate.EditBuffer;
import com.google.android.accessibility.braille.common.translate.EditBufferUnContracted;
import com.google.android.accessibility.braille.common.translate.EditBufferUtils;
import com.google.android.accessibility.braille.interfaces.BrailleCharacter;
import com.google.android.accessibility.braille.interfaces.ScreenReaderActionPerformer.ScreenReaderAction;
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleIme;
import com.google.android.accessibility.utils.FocusFinder;
import com.google.android.accessibility.utils.OwnKeyboards;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.common.annotations.VisibleForTesting;

/**
 * Handles user input and provides feedback within the Braille IME. This class utilizes {@link
 * SupportedCommand} to perform its functions.
 */
public class BrailleImeActor {
  private final Context context;
  private final TalkBackForBrailleIme talkBackForBrailleIme;
  private final TypoHandler typoHandler;
  private final FeedbackManager feedbackManager;
  private final Callback callback;
  private final Handler handler;

  /** Callback for actions which request InputMethodService. */
  public interface Callback {
    void hideBrailleKeyboard();

    void switchToNextInputMethod();

    void showContextMenu();

    void performEditorAction();

    /** Submits the text, as the Submit text gesture does. */
    void submitText();

    /** Keeps the dots facing the way they are now, or lets them follow the device again. */
    void toggleOrientationLock();

    void switchToNextBrailleTable();

    /** Starts searching for an emoji to insert by words of its name. */
    void startEmojiSearch();

    boolean isConnectionValid();

    ImeConnection getImeConnection();

    EditBuffer getEditBuffer();

    /** Returns the active buffered typing session, or null when typing directly into the field. */
    default @Nullable BufferedBrailleSession getBufferedSession() {
      return null;
    }

    /** Flushes any locally buffered braille edits to the real text field. */
    default void flushBufferedSession() {}

    /** Resyncs the local buffer after an external field edit such as paste or cut. */
    default void resyncBufferedSessionLater() {}
  }

  public BrailleImeActor(
      Context context,
      Callback callback,
      TalkBackForBrailleIme talkBackForBrailleIme,
      FeedbackManager feedbackManager) {
    this.context = context;
    // Do not recreate the TypoHandler every time keyboard is up because TalkBack performs typo
    // correction makes IME restart views but user won't aware. If we recreate, the data will all
    // lost. So making the TypoHandler keep as-it but only renew its InputConnection.
    this.typoHandler =
        new TypoHandler(
            context,
            new TypoHandler.Callback() {
              @Override
              public InputConnection getInputConnection() {
                return callback.getImeConnection().inputConnection;
              }

              @Override
              public FocusFinder getFocusFinder() {
                return talkBackForBrailleIme.createFocusFinder();
              }

              @Override
              public boolean performAction(ScreenReaderAction action, Object... arg) {
                return talkBackForBrailleIme.performAction(action, arg);
              }
            },
            BrailleCommonTalkBackSpeaker.getInstance());
    this.callback = callback;
    this.feedbackManager = feedbackManager;
    this.talkBackForBrailleIme = talkBackForBrailleIme;
    this.handler = new Handler();
  }

  /**
   * Types [brailleChar]. [feedback], the typing sound and vibration, runs once earlier speech is
   * stopped and before the cell is translated and sent to the field.
   */
  @Nullable
  public String performTyping(BrailleCharacter brailleChar, Runnable feedback) {
    if (!callback.isConnectionValid()) {
      return null;
    }
    talkBackForBrailleIme.interruptSpeak();
    feedback.run();
    if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
      talkBackForBrailleIme.resetGranularity();
    }
    BufferedBrailleSession buffered = callback.getBufferedSession();
    if (buffered != null && buffered.isActive()) {
      buffered.beginOperation();
      ImeConnection bufferedConnection = callback.getImeConnection();
      // Buffered typing speaks its own diff below; silence EditBufferUnContracted early echo.
      if (callback.getEditBuffer() instanceof EditBufferUnContracted) {
        bufferedConnection =
            new ImeConnection(
                bufferedConnection.inputConnection,
                bufferedConnection.editorInfo,
                ImeConnection.AnnounceType.SILENCE);
      }
      String result = callback.getEditBuffer().appendBraille(bufferedConnection, brailleChar);
      speakBufferedTypingDiff(buffered.consumeOperationDiff(), /* includeWordEcho= */ false);
      return result;
    }
    return callback.getEditBuffer().appendBraille(callback.getImeConnection(), brailleChar);
  }

  /** Returns whether the active input field is a masked password field. */
  public boolean isMaskedPasswordField() {
    return callback.isConnectionValid()
        && BrailleCommonUtils.isMaskedPasswordField(callback.getImeConnection().editorInfo);
  }

  public boolean performAction(BrailleImeAction action) {
    return performAction(action, /* typingSound= */ null);
  }

  public boolean performAction(BrailleImeAction action, @Nullable Runnable typingSound) {
    if (action == null || !callback.isConnectionValid()) {
      return false;
    }
    if (SupportedCommand.getSupportedCommands(context).stream()
        .noneMatch(supportedCommand -> supportedCommand.getBrailleImeAction().equals(action))) {
      return false;
    }
    talkBackForBrailleIme.interruptSpeak();
    if (typingSound != null) {
      typingSound.run();
    }
    BufferedBrailleSession buffered = callback.getBufferedSession();
    boolean bufferedActive = buffered != null && buffered.isActive();
    // Skip accessibility focus round-trip while editing purely inside the local buffer.
    if (!bufferedActive) {
      // Before the granularity checks below, which also depend on the focused node.
      talkBackForBrailleIme.focusInputField();
    }
    ImeConnection imeConnection = callback.getImeConnection();
    boolean result = true;
    switch (action) {
      case HIDE_KEYBOARD -> performTextAction(imeConnection, callback::hideBrailleKeyboard);
      case SWITCH_KEYBOARD -> performTextAction(imeConnection, callback::switchToNextInputMethod);
      case HELP_AND_OTHER_ACTIONS -> performTextAction(imeConnection, callback::showContextMenu);
      case TOGGLE_ORIENTATION_LOCK -> callback.toggleOrientationLock();
      case NEXT_BRAILLE_TABLE -> callback.switchToNextBrailleTable();
      case EMOJI_SEARCH -> callback.startEmojiSearch();
      case NEXT_BRAILLE_MODE -> result = talkBackForBrailleIme.showBrailleCommands();
      case NEXT_GRANULARITY ->
          performTextAction(imeConnection, ScreenReaderAction.NEXT_READING_CONTROL);
      case PREVIOUS_GRANULARITY ->
          performTextAction(imeConnection, ScreenReaderAction.PREVIOUS_READING_CONTROL);
      case PASTE -> {
        performTextAction(imeConnection, ScreenReaderAction.PASTE);
        if (bufferedActive) callback.resyncBufferedSessionLater();
      }
      case CUT -> {
        performTextAction(imeConnection, ScreenReaderAction.CUT);
        if (bufferedActive) callback.resyncBufferedSessionLater();
      }
      case COPY -> performTextAction(imeConnection, ScreenReaderAction.COPY);
      case SUBMIT_TEXT -> performTextAction(imeConnection, callback::submitText);
      case ADD_SPACE_OR_NEXT_ITEM -> {
        if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
          if (!typoHandler.nextSuggestion()) {
            BrailleCommonTalkBackSpeaker.getInstance()
                .speak(
                    context.getString(
                        typoHandler.isGrammarMistake()
                            ? R.string.no_grammar_suggestion_available_announcement
                            : R.string.no_spelling_suggestion_available_announcement));
          }
        } else if (bufferedActive) {
          buffered.beginOperation();
          callback.getEditBuffer().appendSpace(imeConnection);
          speakBufferedTypingDiff(buffered.consumeOperationDiff(), /* includeWordEcho= */ true);
        } else {
          callback.getEditBuffer().appendSpace(imeConnection);
        }
      }
      case ADD_NEWLINE -> {
        if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
          result = typoHandler.confirmSuggestion();
          if (!result) {
            feedbackManager.emitFeedback(FeedbackManager.Type.NAVIGATE_OUT_OF_BOUNDS);
          }
        } else if (bufferedActive) {
          buffered.beginOperation();
          callback.getEditBuffer().appendNewline(imeConnection);
          speakBufferedTypingDiff(buffered.consumeOperationDiff(), /* includeWordEcho= */ true);
        } else {
          callback.getEditBuffer().appendNewline(imeConnection);
        }
      }
      case DELETE_CHARACTER_OR_PREVIOUS_ITEM -> {
        if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
          if (!typoHandler.previousSuggestion()) {
            BrailleCommonTalkBackSpeaker.getInstance()
                .speak(
                    context.getString(
                        typoHandler.isGrammarMistake()
                            ? R.string.no_grammar_suggestion_available_announcement
                            : R.string.no_spelling_suggestion_available_announcement));
          }
        } else if (bufferedActive) {
          buffered.beginOperation();
          callback.getEditBuffer().deleteCharacterBackward(imeConnection);
          speakBufferedDeleteDiff(buffered.consumeOperationDiff());
        } else {
          callback.getEditBuffer().deleteCharacterBackward(imeConnection);
        }
      }
      case DELETE_WORD -> {
        if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
          result = typoHandler.undoConfirmSuggestion();
          if (!result) {
            feedbackManager.emitFeedback(FeedbackManager.Type.NAVIGATE_OUT_OF_BOUNDS);
          }
        } else if (bufferedActive) {
          buffered.beginOperation();
          callback.getEditBuffer().deleteWord(imeConnection);
          speakBufferedDeleteDiff(buffered.consumeOperationDiff());
        } else {
          callback.getEditBuffer().deleteWord(imeConnection);
        }
      }
      case MOVE_CURSOR_FORWARD -> {
        if (bufferedActive) {
          CursorGranularity granularity = talkBackForBrailleIme.getCurrentTextGranularity();
          BufferedBrailleSession.MoveUnit unit = toBufferedMoveUnit(granularity);
          if (unit != null) {
            if (callback.getEditBuffer().moveCursorForward(imeConnection)) {
              BrailleCommonTalkBackSpeaker.getInstance().playInsertionPointMovedSound();
            } else {
              moveBufferedCursor(buffered, imeConnection, unit, /* forward= */ true);
            }
            break;
          }
        }
        if (talkBackForBrailleIme.shouldUseCharacterGranularity()) {
          if (!callback.getEditBuffer().moveCursorForward(imeConnection)) {
            performTextAction(imeConnection, ScreenReaderAction.FOCUS_NEXT_CHARACTER);
          }
        } else {
          performTextAction(
              imeConnection,
              ScreenReaderAction.NAVIGATE_BY_READING_GRANULARITY_OR_ADJUST_READING_CONTROL_FORWARD);
          handler.post(
              () -> {
                if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
                  typoHandler.updateTypoTarget();
                }
              });
        }
      }
      case MOVE_CURSOR_BACKWARD -> {
        if (bufferedActive) {
          CursorGranularity granularity = talkBackForBrailleIme.getCurrentTextGranularity();
          BufferedBrailleSession.MoveUnit unit = toBufferedMoveUnit(granularity);
          if (unit != null) {
            if (callback.getEditBuffer().moveCursorBackward(imeConnection)) {
              BrailleCommonTalkBackSpeaker.getInstance().playInsertionPointMovedSound();
            } else {
              moveBufferedCursor(buffered, imeConnection, unit, /* forward= */ false);
            }
            break;
          }
        }
        if (talkBackForBrailleIme.shouldUseCharacterGranularity()) {
          if (!callback.getEditBuffer().moveCursorBackward(imeConnection)) {
            performTextAction(imeConnection, ScreenReaderAction.FOCUS_PREVIOUS_CHARACTER);
          }
        } else {
          performTextAction(
              imeConnection,
              ScreenReaderAction
                  .NAVIGATE_BY_READING_GRANULARITY_OR_ADJUST_READING_CONTROL_BACKWARD);
          handler.post(
              () -> {
                if (talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
                  typoHandler.updateTypoTarget();
                }
              });
        }
      }
      case NEXT_CHARACTER -> {
        if (callback.getEditBuffer().moveCursorForward(imeConnection)) {
          if (bufferedActive) {
            BrailleCommonTalkBackSpeaker.getInstance().playInsertionPointMovedSound();
          }
        } else if (bufferedActive) {
          moveBufferedCursor(
              buffered, imeConnection, BufferedBrailleSession.MoveUnit.CHARACTER, true);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_NEXT_CHARACTER);
        }
      }
      case PREVIOUS_CHARACTER -> {
        if (callback.getEditBuffer().moveCursorBackward(imeConnection)) {
          if (bufferedActive) {
            BrailleCommonTalkBackSpeaker.getInstance().playInsertionPointMovedSound();
          }
        } else if (bufferedActive) {
          moveBufferedCursor(
              buffered, imeConnection, BufferedBrailleSession.MoveUnit.CHARACTER, false);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_PREVIOUS_CHARACTER);
        }
      }
      case NEXT_WORD -> {
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.WORD, true);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_NEXT_WORD);
        }
      }
      case PREVIOUS_WORD -> {
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.WORD, false);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_PREVIOUS_WORD);
        }
      }
      case NEXT_LINE -> {
        if (!EditBufferUtils.isMultiLineField(imeConnection.editorInfo.inputType)) {
          return false;
        }
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.LINE, true);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_NEXT_LINE);
        }
      }
      case PREVIOUS_LINE -> {
        if (!EditBufferUtils.isMultiLineField(imeConnection.editorInfo.inputType)) {
          return false;
        }
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.LINE, false);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.FOCUS_PREVIOUS_LINE);
        }
      }
      case BEGINNING_OF_PAGE -> {
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.START, false);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.CURSOR_TO_BEGINNING);
        }
      }
      case END_OF_PAGE -> {
        if (bufferedActive) {
          moveBufferedCursor(buffered, imeConnection, BufferedBrailleSession.MoveUnit.END, true);
        } else {
          performTextAction(imeConnection, ScreenReaderAction.CURSOR_TO_END);
        }
      }
      case SELECT_NEXT_CHARACTER ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_NEXT_CHARACTER);
      case SELECT_PREVIOUS_CHARACTER ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_PREVIOUS_CHARACTER);
      case SELECT_NEXT_WORD ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_NEXT_WORD);
      case SELECT_PREVIOUS_WORD ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_PREVIOUS_WORD);
      case SELECT_NEXT_LINE -> {
        // TODO: As the text selection for line granularity movement does not work, we
        // mask off the action of selecting text by line.
        // performTextAction(imeConnection, ScreenReaderAction.SELECT_NEXT_LINE);
        return false;
      }
      case SELECT_PREVIOUS_LINE -> {
        // TODO: As the text selection for line granularity movement does not work, we
        // mask off the action of selecting text by line.
        // performTextAction(imeConnection, ScreenReaderAction.SELECT_PREVIOUS_LINE);
        return false;
      }
      case SELECT_ALL -> performTextAction(imeConnection, ScreenReaderAction.SELECT_ALL);
      case SELECT_CURRENT_TO_START ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_CURRENT_TO_START);
      case SELECT_CURRENT_TO_END ->
          performTextAction(imeConnection, ScreenReaderAction.SELECT_CURRENT_TO_END);
      default -> {
        return false;
      }
    }
    return result;
  }

  /** Plays the delete-boundary sound when nothing remains to delete. */
  public void playNothingToDeleteSound() {
    feedbackManager.emitFeedback(FeedbackManager.Type.NAVIGATE_OUT_OF_BOUNDS);
  }

  /** Returns whether a backward delete would have no text to remove. */
  public boolean isNothingToDelete() {
    if (!callback.isConnectionValid()
        || talkBackForBrailleIme.isCurrentGranularityTypoCorrection()) {
      return false;
    }
    ImeConnection imeConnection = callback.getImeConnection();
    EditBuffer editBuffer = callback.getEditBuffer();
    if (editBuffer != null
        && editBuffer.getHoldingsInfo(imeConnection).holdings().array().length != 0) {
      return false;
    }
    BufferedBrailleSession buffered = callback.getBufferedSession();
    if (buffered != null && buffered.isActive()) {
      return buffered.isNothingToDelete();
    }
    InputConnection inputConnection = imeConnection.inputConnection;
    return TextUtils.isEmpty(inputConnection.getSelectedText(0))
        && TextUtils.isEmpty(inputConnection.getTextBeforeCursor(1, 0));
  }

  private void performTextAction(
      ImeConnection imeConnection, ScreenReaderAction screenReaderAction) {
    performTextAction(
        imeConnection,
        () -> {
          BufferedBrailleSession buffered = callback.getBufferedSession();
          if (buffered != null && buffered.isActive()) {
            // Focus sync was skipped at the start of performAction while using the local buffer.
            talkBackForBrailleIme.focusInputField();
          }
          talkBackForBrailleIme.performAction(screenReaderAction);
        });
  }

  private void performTextAction(ImeConnection imeConnection, Runnable runnable) {
    EditBuffer editBuffer = callback.getEditBuffer();
    BufferedBrailleSession buffered = callback.getBufferedSession();
    boolean flushedBuffer = false;
    if (buffered != null && buffered.isActive() && buffered.isDirty()) {
      callback.flushBufferedSession();
      flushedBuffer = true;
    }
    // Also a word whose text is shown as composing text, which is otherwise left where it is and
    // replaced there by the next cells, wherever the cursor is moved.
    if (editBuffer != null && editBuffer.hasHoldings(imeConnection)) {
      editBuffer.commit(imeConnection);
      if (buffered != null && buffered.isActive()) {
        callback.flushBufferedSession();
      }
      handler.post(runnable);
    } else if (flushedBuffer) {
      handler.post(runnable);
    } else {
      runnable.run();
    }
  }

  private static @Nullable BufferedBrailleSession.MoveUnit toBufferedMoveUnit(
      @Nullable CursorGranularity granularity) {
    if (granularity == null) {
      return null;
    }
    return switch (granularity) {
      case CHARACTER -> BufferedBrailleSession.MoveUnit.CHARACTER;
      case WORD -> BufferedBrailleSession.MoveUnit.WORD;
      case LINE -> BufferedBrailleSession.MoveUnit.LINE;
      case PARAGRAPH -> BufferedBrailleSession.MoveUnit.PARAGRAPH;
      default -> null;
    };
  }

  private void moveBufferedCursor(
      BufferedBrailleSession buffered,
      ImeConnection imeConnection,
      BufferedBrailleSession.MoveUnit unit,
      boolean forward) {
    EditBuffer editBuffer = callback.getEditBuffer();
    if (editBuffer != null && editBuffer.hasHoldings(imeConnection)) {
      editBuffer.commit(imeConnection);
    }
    BufferedBrailleSession.CursorMoveResult move = buffered.moveCursor(unit, forward);
    if (!move.getMoved()) {
      feedbackManager.emitFeedback(FeedbackManager.Type.NAVIGATE_OUT_OF_BOUNDS);
      return;
    }
    BrailleCommonTalkBackSpeaker.getInstance().playInsertionPointMovedSound();
    String spoken = move.getSpokenText();
    if (!TextUtils.isEmpty(spoken)) {
      EditBufferUtils.speak(context, BrailleCommonTalkBackSpeaker.getInstance(), spoken);
    }
  }

  private void speakBufferedTypingDiff(
      BufferedBrailleSession.OperationDiff diff, boolean includeWordEcho) {
    boolean echoChars = talkBackForBrailleIme.shouldEchoBrailleCharacters(/* fromBrailleDisplay= */ false);
    boolean echoWords =
        includeWordEcho
            && talkBackForBrailleIme.shouldEchoBrailleWords(/* fromBrailleDisplay= */ false);
    if (diff.getPasswordMode()) {
      if (!TextUtils.isEmpty(diff.getInserted())) {
        if (OwnKeyboards.hadRecentBraillePasswordSound(SystemClock.uptimeMillis())) {
          return;
        }
        // Braille display has no typingSound callback, so play password sound here if enabled.
        if (BrailleCommonTalkBackSpeaker.getInstance().playPasswordTypingSound()) {
          OwnKeyboards.markBraillePasswordSound();
          return;
        }
        if (echoChars) {
          EditBufferUtils.speak(context, BrailleCommonTalkBackSpeaker.getInstance(), "\u2022");
        }
      }
      return;
    }
    if (echoWords && !TextUtils.isEmpty(diff.getCompletedWord())) {
      EditBufferUtils.speak(
          context, BrailleCommonTalkBackSpeaker.getInstance(), diff.getCompletedWord());
      return;
    }
    if (echoChars && !TextUtils.isEmpty(diff.getInserted())) {
      EditBufferUtils.speak(
          context, BrailleCommonTalkBackSpeaker.getInstance(), diff.getInserted());
    }
  }

  private void speakBufferedDeleteDiff(BufferedBrailleSession.OperationDiff diff) {
    if (TextUtils.isEmpty(diff.getDeleted())) {
      return;
    }
    String spoken = diff.getPasswordMode() ? "\u2022" : diff.getDeleted();
    EditBufferUtils.speakDelete(context, BrailleCommonTalkBackSpeaker.getInstance(), spoken);
  }

  @VisibleForTesting
  public TypoHandler testing_getTypoHandler() {
    return typoHandler;
  }
}
