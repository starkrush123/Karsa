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

package com.google.android.accessibility.talkback.remote

import android.content.Context
import android.view.Menu
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.contextmenu.ContextMenu
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem
import com.google.android.accessibility.talkback.contextmenu.ListSubMenu
import com.google.android.accessibility.utils.FormFactorUtils

/** Populates the Karsa Remote submenu inside Karsa Menu, mirroring NVDA's Tools > Remote menu. */
object RemoteMenuProcessor {

  @JvmStatic
  fun prepareSubMenu(context: Context, subMenu: ListSubMenu): Boolean {
    if (FormFactorUtils.isAndroidWear() || !RemotePrefs.isEnabled(context)) {
      return false
    }
    val snap = RemoteSessionManager.getSnapshot()

    // Connect and Disconnect are mutually exclusive, matching NVDA PR #17853.
    if (snap.isActive) {
      addAction(context, subMenu, R.string.remote_action_disconnect) {
        RemoteSessionManager.requestDisconnect(context, forceImmediate = false)
      }
    } else {
      addAction(context, subMenu, R.string.remote_action_connect) {
        RemoteDialogActivity.launchConnect(context)
      }
    }

    if (snap.state == RemoteSessionManager.ConnectionState.CONNECTED && snap.isLeader) {
      addAction(
        context,
        subMenu,
        if (snap.controllingRemote) R.string.remote_action_switch_local
        else R.string.remote_action_switch_remote,
      ) {
        RemoteSessionManager.toggleControlTarget(context)
      }
    }

    if (snap.isActive && snap.isLeader) {
      addAction(
        context,
        subMenu,
        if (snap.remoteMuted) R.string.remote_action_unmute else R.string.remote_action_mute,
      ) {
        RemoteSessionManager.toggleMuteRemote(context)
      }
    }

    if (snap.state == RemoteSessionManager.ConnectionState.CONNECTED) {
      addAction(context, subMenu, R.string.remote_action_push_clipboard) {
        RemoteSessionManager.pushClipboard(context)
      }
    }

    if (snap.state == RemoteSessionManager.ConnectionState.CONNECTED && snap.isLeader) {
      addAction(context, subMenu, R.string.remote_action_send_text) {
        RemoteSessionManager.openSendTextDialog(context)
      }
    }

    if (snap.config != null || RemotePrefs.getQuickConnectConfig(context) != null) {
      addAction(context, subMenu, R.string.remote_action_copy_link) {
        RemoteSessionManager.copyConnectionLink(context)
      }
    }

    return true
  }

  private fun addAction(context: Context, subMenu: ListSubMenu, titleRes: Int, action: () -> Unit) {
    val item =
      ContextMenu.createMenuItem(
        context,
        Menu.NONE,
        Menu.NONE,
        Menu.NONE,
        context.getString(titleRes),
      )
    item.setOnMenuItemClickListener {
      action()
      true
    }
    item.deferredType = ContextMenuItem.DeferredType.WINDOWS_STABLE
    subMenu.add(item)
  }
}
