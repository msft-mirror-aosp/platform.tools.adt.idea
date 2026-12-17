/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.streaming.core

import com.android.annotations.concurrency.AnyThread
import com.android.annotations.concurrency.GuardedBy
import com.android.annotations.concurrency.UiThread
import com.android.annotations.concurrency.WorkerThread
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.UIUtil
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.beans.PropertyChangeListener
import java.io.IOException

/** Synchronizes clipboards between the host and a connected physical or virtual device. */
internal abstract class AbstractClipboardSynchronizer : CopyPasteManager.ContentChangedListener, Disposable {

  protected var lastClipboardText = ""
  @Volatile
  protected var isDisposed = false
    private set

  private val stateLock = Any()
  @GuardedBy("stateLock") private var clipboardGeneration = 0
  @GuardedBy("stateLock") private var syncGeneration = 0
  @GuardedBy("stateLock") private var forceSendPending = false
  private var settingHostTransferable: Transferable? = null // Accessed only on the EDT.

  private val copyPasteManager = CopyPasteManager.getInstance()
  private val focusOwnerListener = PropertyChangeListener { event ->
    // CopyPasteManager.ContentChangedListener doesn't receive notifications for all clipboard
    // changes that happen outside Studio. To compensate for that we also set the device clipboard
    // when Studio gains focus.
    if (event.newValue != null && event.oldValue == null) {
      // Studio gained focus.
      synchronizeDeviceClipboard(forceSend = false)
    }
  }

  /** Must be called by the subclasses in their constructors. */
  protected fun initialize(disposableParent: Disposable) {
    Disposer.register(disposableParent, this)
    copyPasteManager.addContentChangedListener(this, this)
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("focusOwner", focusOwnerListener)
  }

  override fun dispose() {
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removePropertyChangeListener("focusOwner", focusOwnerListener)
    isDisposed = true
    lastClipboardText = ""
  }

  /**
   * Sets the device clipboard to have the same content as the host clipboard unless the host clipboard is empty and [forceSend] is false.
   */
  @Suppress("WrongThread")
  @AnyThread
  fun synchronizeDeviceClipboard(forceSend: Boolean = false) {
    val generation: Int
    val syncGen: Int
    val effectiveForceSend: Boolean
    synchronized(stateLock) {
      if (forceSend) {
        forceSendPending = true
      }
      // Preserve a pending forceSend so an overlapping forceSend = false call on an empty clipboard still dispatches to the EDT.
      effectiveForceSend = forceSendPending
      generation = clipboardGeneration
      syncGen = ++syncGeneration
    }
    val application = ApplicationManager.getApplication()
    if (application.isDispatchThread) {
      application.executeOnPooledThread { doSynchronizeDeviceClipboard(effectiveForceSend, generation, syncGen) }
    } else {
      doSynchronizeDeviceClipboard(effectiveForceSend, generation, syncGen)
    }
  }

  @WorkerThread
  private fun doSynchronizeDeviceClipboard(forceSend: Boolean, generation: Int, syncGen: Int) {
    val text = copyPasteManager.getContents(DataFlavor.stringFlavor) ?: ""
    if (forceSend || text.isNotEmpty()) {
      EventQueue.invokeLater {
        val effectiveForceSend = consumeForceSendIfCurrent(generation, syncGen) ?: return@invokeLater
        setDeviceClipboard(text, forceSend = effectiveForceSend)
      }
    }
  }

  @UiThread abstract fun setDeviceClipboard(text: String, forceSend: Boolean)

  @AnyThread
  override fun contentChanged(oldTransferable: Transferable?, newTransferable: Transferable?) {
    if (newTransferable != null && EventQueue.isDispatchThread() && newTransferable === settingHostTransferable) {
      return
    }
    val generation = synchronized(stateLock) { ++clipboardGeneration }
    UIUtil.invokeLaterIfNeeded { // This is safe because this code doesn't touch PSI or VFS.
      val forceSend = consumeForceSendIfCurrent(generation) ?: return@invokeLaterIfNeeded
      val text = newTransferable?.getText()
      if (text != null || forceSend) {
        setDeviceClipboard(text ?: "", forceSend = forceSend)
      }
    }
  }

  @AnyThread
  fun onDeviceClipboardChanged(text: String, isCurrent: () -> Boolean = { true }) {
    val generation =
      synchronized(stateLock) {
        if (isDisposed || forceSendPending || !isCurrent()) {
          return
        }
        ++clipboardGeneration
      }
    UIUtil.invokeLaterIfNeeded { // This is safe because this code doesn't touch PSI or VFS.
      synchronized(stateLock) {
        if (isDisposed || clipboardGeneration != generation || forceSendPending || !isCurrent()) {
          return@invokeLaterIfNeeded
        }
      }
      if (text != lastClipboardText) {
        lastClipboardText = text
        val selection = StringSelection(text)
        settingHostTransferable = selection
        try {
          copyPasteManager.setContents(selection)
        } finally {
          settingHostTransferable = null
          synchronized(stateLock) {
            // Invalidate any in-flight synchronizeDeviceClipboard read that may have preceded setContents.
            if (!forceSendPending) {
              ++syncGeneration
            }
          }
        }
      }
    }
  }

  /**
   * Returns and clears [forceSendPending] if [generation] (and [syncGen], when specified) still match the current state, or `null` if a
   * newer update has superseded this callback.
   */
  private fun consumeForceSendIfCurrent(generation: Int, syncGen: Int? = null): Boolean? {
    synchronized(stateLock) {
      if (clipboardGeneration != generation || (syncGen != null && syncGeneration != syncGen)) {
        return null
      }
      return forceSendPending.also { forceSendPending = false }
    }
  }

  private fun Transferable.getText(): String? {
    return try {
      getTransferData(DataFlavor.stringFlavor) as? String
    } catch (e: UnsupportedFlavorException) {
      null
    } catch (e: IOException) {
      null
    }
  }
}
