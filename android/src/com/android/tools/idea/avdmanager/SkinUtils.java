/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.tools.idea.avdmanager;

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import org.jetbrains.annotations.NotNull;

public final class SkinUtils {
  @NotNull
  private static final Path NO_SKIN = noSkin(FileSystems.getDefault());

  private SkinUtils() {
  }

  @NotNull
  public static Path noSkin() {
    return NO_SKIN;
  }

  @NotNull
  public static Path noSkin(@NotNull FileSystem fileSystem) {
    return fileSystem.getPath("_no_skin");
  }

  /**
   * Returns false for paths containing NUL bytes, UNC or Windows device prefixes (two leading
   * forward or back slashes), Windows drive-relative prefixes (an ASCII drive letter and colon,
   * optionally after a single leading slash, not immediately followed by a separator), or
   * parent-directory ({@code ..}) segments under either separator. Relative skin names, {@code
   * _no_skin}, empty paths, and local absolute custom skin paths remain valid.
   */
  public static boolean isValidSkinPath(@NotNull String path) {
    if (path.indexOf('\0') >= 0) {
      return false;
    }
    int length = path.length();
    if (length >= 2 && isPathSeparator(path.charAt(0)) && isPathSeparator(path.charAt(1))) {
      return false;
    }
    int driveStart = (length > 0 && isPathSeparator(path.charAt(0))) ? 1 : 0;
    if (length - driveStart >= 2
        && isAsciiLetter(path.charAt(driveStart))
        && path.charAt(driveStart + 1) == ':'
        && (length - driveStart < 3 || !isPathSeparator(path.charAt(driveStart + 2)))) {
      return false;
    }
    int start = 0;
    for (int i = 0; i <= length; i++) {
      if (i == length || isPathSeparator(path.charAt(i))) {
        if (i - start == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.') {
          return false;
        }
        start = i + 1;
      }
    }
    return true;
  }

  private static boolean isAsciiLetter(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
  }

  private static boolean isPathSeparator(char c) {
    return c == '/' || c == '\\';
  }
}
