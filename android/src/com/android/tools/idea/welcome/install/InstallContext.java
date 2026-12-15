/*
 * Copyright (C) 2014 The Android Open Source Project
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
package com.android.tools.idea.welcome.install;

import com.android.tools.idea.welcome.wizard.ProgressStep;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import java.io.File;
import org.jetbrains.annotations.NotNull;

/**
 * Keeps installation process state.
 */
public class InstallContext {
  @NotNull private final ProgressStep myProgressStep;

  public InstallContext(@NotNull File tempDirectory, @NotNull ProgressStep progressStep) {
    myProgressStep = progressStep;
  }

  public void attachToProcess(ProcessHandler processHandler) {
    myProgressStep.attachToProcess(processHandler);
  }

  public ProgressIndicator getProgressIndicator() {
    return myProgressStep.getProgressIndicator();
  }

  public void checkCanceled() throws InstallationCancelledException {
    if (myProgressStep.isCanceled()) {
      throw new InstallationCancelledException();
    }
  }

  public void print(String message, ConsoleViewContentType contentType) {
    myProgressStep.print(message, contentType);
  }

  public void run(@NotNull Operation operation, double progressRatio)
      throws WizardException, InstallationCancelledException {
    checkCanceled();
    try {
      if (progressRatio == 0.0) {
        operation.run(new EmptyProgressIndicator());
        return;
      }
      Wrapper wrapper = new Wrapper(operation);
      myProgressStep.run(wrapper, progressRatio);
      wrapper.rethrowIfFailed();
    }
    catch (ProcessCanceledException e) {
      throw new InstallationCancelledException();
    }
  }

  @FunctionalInterface
  public interface Operation {
    void run(@NotNull ProgressIndicator indicator) throws WizardException, InstallationCancelledException;
  }

  private static class Wrapper implements Runnable {
    private final Operation myOperation;
    private volatile Exception myException;

    private Wrapper(Operation operation) {
      myOperation = operation;
    }

    @Override
    public void run() {
      try {
        ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
        myOperation.run(indicator != null ? indicator : new EmptyProgressIndicator());
      }
      catch (RuntimeException e) {
        throw e;
      }
      catch (Exception e) {
        myException = e;
      }
    }

    private void rethrowIfFailed() throws WizardException, InstallationCancelledException {
      if (myException instanceof WizardException) {
        throw (WizardException)myException;
      }
      if (myException instanceof InstallationCancelledException) {
        throw (InstallationCancelledException)myException;
      }
      if (myException != null) {
        throw new RuntimeException(myException);
      }
    }
  }
}
