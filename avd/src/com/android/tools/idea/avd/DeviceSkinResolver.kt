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
package com.android.tools.idea.avd

import com.android.tools.idea.avdmanager.SkinUtils
import java.nio.file.Path

internal object DeviceSkinResolver {
  /**
   * If a system image skin has the same suffix as deviceSkin (including separators), returns the system image skin. Otherwise, resolves
   * deviceSkin against sdk or deviceArtResources (depending on which one is null). If resolving against deviceArtResources, also renames a
   * handful of Wear OS skins.
   *
   * @param deviceSkin the device definition skin
   * @param imageSkins the system image skins
   * @param sdk the path to the Android SDK
   * @param deviceArtResources the device-art-resources subdirectory, under the Android Studio application directory, containing the skins
   *   shipped with Studio
   * @return an absolute path if imageSkins, sdk, and deviceArtResources are absolute. Returns deviceSkin as is if it's already absolute,
   *   the empty path, _no_skin, or if both sdk and deviceArtResources are null. Returns _no_skin if deviceSkin fails
   *   [SkinUtils.isValidSkinPath], has no file name, or resolves to or outside the target skins directory.
   */
  fun resolve(deviceSkin: Path, imageSkins: Iterable<Path>, sdk: Path?, deviceArtResources: Path?): Path {
    val fileSystem = deviceSkin.fileSystem
    val noSkin = SkinUtils.noSkin(fileSystem)
    if (!SkinUtils.isValidSkinPath(deviceSkin.toString())) {
      return noSkin
    }
    val emptyPath = fileSystem.getPath("")
    when {
      deviceSkin.fileName == null -> return noSkin
      deviceSkin.isAbsolute -> return deviceSkin
      deviceSkin == emptyPath -> return deviceSkin
      deviceSkin == noSkin -> return deviceSkin
      deviceSkin.normalize() == emptyPath -> return noSkin
    }

    val imageSkin = imageSkins.find { it.endsWith(deviceSkin) }

    if (imageSkin != null) {
      return imageSkin
    }

    return when {
      sdk != null -> resolveWithin(sdk.resolve("skins"), deviceSkin.toString()) ?: noSkin
      deviceArtResources != null -> convertWearOsFileName(deviceSkin)?.let { resolveWithin(deviceArtResources, it) } ?: noSkin
      else -> deviceSkin
    }
  }

  private fun resolveWithin(baseDir: Path, relative: String): Path? {
    val normalizedBase = baseDir.normalize()
    val resolved = normalizedBase.resolve(relative).normalize()
    return resolved.takeIf { it != normalizedBase && it.startsWith(normalizedBase) }
  }

  private fun convertWearOsFileName(deviceSkin: Path): String? =
    when (val fileName = deviceSkin.fileName?.toString()) {
      "WearLargeRound" -> "wearos_large_round"
      "WearRect" -> "wearos_rect"
      "WearSmallRound" -> "wearos_small_round"
      "WearSquare" -> "wearos_square"
      else -> fileName
    }
}
