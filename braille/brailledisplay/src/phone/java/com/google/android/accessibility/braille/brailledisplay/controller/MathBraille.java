/* Copyright 2026 SandFly contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.braille.brailledisplay.controller;

import android.content.Context;
import android.text.SpannableStringBuilder;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.braille.common.BrailleUserPreferences;
import com.google.android.accessibility.utils.math.AccessibilityMath;
import com.google.android.accessibility.utils.math.LatexParser;
import com.google.android.accessibility.utils.math.MathNode;
import com.google.android.accessibility.utils.math.MathText;
import com.google.android.accessibility.utils.math.NemethWriter;
import com.google.android.accessibility.utils.math.UebMathWriter;
import java.util.List;

/**
 * Math on a braille display, in Nemeth or UEB technical notation as the Math braille code setting
 * says: MathML equations, and LaTeX in the text of items that aren't text fields. The cells are
 * Unicode braille, which the braille tables pass through as they are.
 */
final class MathBraille {
  /** Nemeth Code indicators around Nemeth inside literary braille. */
  private static final String NEMETH_OPEN = "\u2838\u2829";

  private static final String NEMETH_CLOSE = "\u2838\u2831";

  private MathBraille() {}

  /** Braille for [node] when it is the top of a MathML equation, or null. */
  static @Nullable CharSequence format(Context context, AccessibilityNodeInfoCompat node) {
    try {
      if (!AccessibilityMath.INSTANCE.isMathRoot(node)) {
        return null;
      }
      MathNode math = AccessibilityMath.INSTANCE.read(node);
      return math == null ? null : write(context, math);
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Replaces the LaTeX in [text] with math braille, for an item that isn't a text field. */
  static void replaceLatex(Context context, SpannableStringBuilder text) {
    if (!BrailleUserPreferences.readLatexAsMath(context)) {
      return;
    }
    List<MathText.Span> spans;
    try {
      spans = MathText.INSTANCE.latexSpans(text);
    } catch (RuntimeException e) {
      return;
    }
    if (spans.isEmpty()) {
      return;
    }
    boolean nemeth = BrailleUserPreferences.readMathCodeIsNemeth(context);
    // From the end, so that earlier positions stay right.
    for (int i = spans.size() - 1; i >= 0; i--) {
      MathText.Span span = spans.get(i);
      String cells = write(nemeth, LatexParser.INSTANCE.parse(span.getLatex()));
      if (nemeth) {
        cells = NEMETH_OPEN + "\u2800" + cells + "\u2800" + NEMETH_CLOSE;
      }
      text.replace(span.getStart(), span.getEnd(), cells);
    }
  }

  private static String write(Context context, MathNode math) {
    return write(BrailleUserPreferences.readMathCodeIsNemeth(context), math);
  }

  private static String write(boolean nemeth, MathNode math) {
    return nemeth ? NemethWriter.INSTANCE.write(math) : UebMathWriter.INSTANCE.write(math);
  }
}
