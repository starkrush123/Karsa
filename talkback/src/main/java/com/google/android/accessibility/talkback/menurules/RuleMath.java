/* Copyright 2026 SandFly contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.menurules;

import android.content.Context;
import android.view.Menu;
import androidx.annotation.StringRes;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem.DeferredType;
import com.google.android.accessibility.talkback.math.MathExplorer;
import com.google.android.accessibility.talkback.math.MathReading;
import com.google.android.accessibility.utils.ClipboardHistory;
import com.google.android.accessibility.utils.math.LatexWriter;
import com.google.android.accessibility.utils.math.MathNode;
import com.google.android.accessibility.utils.math.NemethWriter;
import com.google.android.accessibility.utils.math.UnicodeMathWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Math, in the TalkBack menu when the focused item has math: Explore math, and copying the math as
 * LaTeX, Nemeth braille or plain text.
 */
public class RuleMath extends NodeMenuRule {

  public RuleMath() {
    super(
        R.string.pref_show_context_menu_math_setting_key,
        R.bool.pref_show_context_menu_math_default);
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    return MathReading.mathOf(node) != null;
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    MathNode math = MathReading.mathOf(node);
    if (math == null) {
      return items;
    }
    ContextMenuItem explore =
        ContextMenu.createMenuItem(
            context,
            Menu.NONE,
            R.id.math_explore_menu,
            Menu.NONE,
            context.getString(R.string.math_explore));
    explore.setOnMenuItemClickListener(
        clicked -> {
          TalkBackService service = TalkBackService.getInstance();
          return service != null && MathExplorer.start(service, node);
        });
    // The explorer speaks once the menu has closed and focus is back on the item.
    explore.setDeferredType(DeferredType.WINDOWS_STABLE);
    items.add(explore);
    items.add(
        copyItem(
            context,
            R.id.math_copy_latex_menu,
            R.string.math_copy_latex,
            math,
            LatexWriter.INSTANCE::write));
    items.add(
        copyItem(
            context,
            R.id.math_copy_nemeth_menu,
            R.string.math_copy_nemeth,
            math,
            NemethWriter.INSTANCE::write));
    items.add(
        copyItem(
            context,
            R.id.math_copy_text_menu,
            R.string.math_copy_text,
            math,
            UnicodeMathWriter.INSTANCE::write));
    return items;
  }

  private static ContextMenuItem copyItem(
      Context context,
      int id,
      @StringRes int title,
      MathNode math,
      Function<MathNode, String> writer) {
    ContextMenuItem item =
        ContextMenu.createMenuItem(context, Menu.NONE, id, Menu.NONE, context.getString(title));
    item.setOnMenuItemClickListener(
        clicked -> {
          ClipboardHistory.copy(context, writer.apply(math));
          return true;
        });
    return item;
  }

  @Override
  CharSequence getUserFriendlyMenuName(Context context) {
    return context.getString(R.string.math_menu);
  }

  @Override
  boolean isSubMenu() {
    return true;
  }
}
