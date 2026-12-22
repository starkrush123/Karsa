/*
 * Copyright 2026 Karsa contributors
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

package com.google.android.accessibility.talkback.menurules;

import android.content.Context;
import android.view.Menu;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem.DeferredType;
import com.google.android.accessibility.talkback.screengrid.ScreenGrid;
import java.util.ArrayList;
import java.util.List;

/** Adds "Name this point" to the Karsa menu when a screen grid cell is focused. */
public class RuleScreenGridPoint extends NodeMenuRule {

  public RuleScreenGridPoint() {
    super(
        R.string.pref_show_context_menu_name_grid_point_setting_key,
        R.bool.pref_show_context_menu_name_grid_point_default);
  }

  @Override
  public boolean accept(Context context, AccessibilityNodeInfoCompat node) {
    return ScreenGrid.isCell(context, node);
  }

  @Override
  public List<ContextMenuItem> getMenuItemsForNode(
      Context context, AccessibilityNodeInfoCompat node, boolean includeAncestors) {
    List<ContextMenuItem> items = new ArrayList<>();
    if (!ScreenGrid.isCell(context, node)) {
      return items;
    }
    ContextMenuItem item =
        ContextMenu.createMenuItem(
            context,
            Menu.NONE,
            R.id.screen_grid_name_point_menu,
            Menu.NONE,
            context.getString(R.string.screen_grid_name_point));
    item.setOnMenuItemClickListener(clicked -> ScreenGrid.nameCell(context, node));
    // Open the naming dialog only after the menu closes.
    item.setDeferredType(DeferredType.WINDOWS_STABLE);
    item.setSkipRefocusEvents(true);
    items.add(item);
    return items;
  }

  @Override
  CharSequence getUserFriendlyMenuName(Context context) {
    return context.getString(R.string.screen_grid_name_point);
  }

  @Override
  boolean isSubMenu() {
    return false;
  }
}
