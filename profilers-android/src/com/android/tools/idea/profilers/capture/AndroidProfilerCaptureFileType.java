/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.profilers.capture;

import com.android.tools.idea.profilers.capture.unified.UnifiedProfilerEditorProvider;
import com.google.common.annotations.VisibleForTesting;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.fileTypes.INativeFileType;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NotNullLazyKey;
import com.intellij.openapi.vfs.VirtualFile;
import icons.StudioIcons;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.Icon;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Represents a binary file that can be imported into in Android Profiler.
 * <p>
 * Implements {@link INativeFileType} to support opening traces from Device File Manager.
 */
public abstract class AndroidProfilerCaptureFileType implements INativeFileType {

  /** A project's files being opened, so that opening one again before it opens doesn't open it twice. */
  private static final NotNullLazyKey<Set<VirtualFile>, Project> FILES_BEING_OPENED = NotNullLazyKey.createLazyKey(
    AndroidProfilerCaptureFileType.class.getName() + ".FILES_BEING_OPENED",
    project -> ConcurrentHashMap.newKeySet());

  @Override
  public boolean isBinary() {
    return true;
  }

  @Override
  public boolean isReadOnly() {
    return false;
  }

  @Nullable
  @Override
  public Icon getIcon() {
    return StudioIcons.Profiler.Sessions.ALLOCATIONS;
  }

  @Nullable
  @Override
  public String getCharset(@NotNull VirtualFile file, byte[] content) {
    return null;
  }

  @Override
  public boolean openFileInAssociatedApplication(Project project,
                                                 @NotNull VirtualFile file) {
    // Neither provider takes a file of a closed or untrusted project, one that's gone or one that isn't on the local disk, so the
    // platform's fallback applies, as before.
    if (project.isDisposed() || !TrustedProjects.isProjectTrusted(project) || !file.isValid() || !file.isInLocalFileSystem()) {
      return false;
    }
    FileEditorProvider legacyProvider = getLegacyProvider();
    FileEditorProvider unifiedProvider = getUnifiedProvider();
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(project);
    Set<VirtualFile> filesBeingOpened = FILES_BEING_OPENED.getValue(project);
    // A second double-click while the file is checked doesn't open it again, which could import it twice into the Profiler.
    if (!filesBeingOpened.add(file)) {
      return true;
    }
    try {
      new Task.Backgroundable(project, "Opening " + file.getName(), false) {
        private Runnable opening = () -> { };

        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          opening = prepareOpening(project, file, legacyProvider, unifiedProvider, fileEditorManager);
        }

        @Override
        public void onSuccess() {
          // The file may have been deleted while it was checked.
          if (!project.isDisposed() && file.isValid()) {
            opening.run();
          }
        }

        @Override
        public void onFinished() {
          filesBeingOpened.remove(file);
        }
      }.queue();
    }
    catch (RuntimeException | Error e) {
      // onFinished() only runs for a queued task.
      filesBeingOpened.remove(file);
      throw e;
    }
    // Past the checks above a provider always takes the file: the editor if it can show it, the Profiler otherwise.
    return true;
  }

  /**
   * Returns how to open {@code file}, to run on the UI thread: in the editor if the unified provider accepts it, or in the Profiler if the
   * legacy one does. Accepting a Perfetto trace can read the whole file, to tell a heap dump from a System Trace, so this runs off the UI
   * thread. The UI thread then checks the file again, cheaply, through the {@code PerfettoHeapDumpDetector.recentCounts} cache that this
   * call fills.
   */
  @VisibleForTesting
  @NotNull
  protected Runnable prepareOpening(Project project,
                                    @NotNull VirtualFile file,
                                    FileEditorProvider legacyProvider,
                                    FileEditorProvider unifiedProvider,
                                    FileEditorManager fileEditorManager) {
    if (unifiedProvider.accept(project, file)) {
      return () -> fileEditorManager.openFile(file, true);
    }
    if (legacyProvider.accept(project, file)) {
      return () -> legacyProvider.createEditor(project, file);
    }
    return () -> { };
  }

  @VisibleForTesting
  @NotNull
  FileEditorProvider getLegacyProvider() {
    return new AndroidProfilerCaptureEditorProvider();
  }

  @VisibleForTesting
  @NotNull
  FileEditorProvider getUnifiedProvider() {
    return new UnifiedProfilerEditorProvider();
  }


  @Override
  public boolean useNativeIcon() {
    return false;
  }
}
