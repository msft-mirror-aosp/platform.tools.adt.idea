/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.tools.sdk

import com.android.prefs.AndroidLocationsSingleton
import com.android.sdklib.BuildToolInfo
import com.android.sdklib.IAndroidTarget
import com.android.sdklib.devices.DeviceManager
import com.android.sdklib.repository.AndroidSdkHandler
import com.google.common.cache.CacheBuilder
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentMap

class AndroidSdkData private constructor(val sdkHandler: AndroidSdkHandler, val deviceManager: DeviceManager) {

  val location: Path
    get() = checkNotNull(sdkHandler.location)

  val locationFile: File
    get() = location.toFile()

  fun getLatestBuildTool(allowPreview: Boolean): BuildToolInfo? =
    sdkHandler.getLatestBuildTool(LoggerProgressIndicator(javaClass), allowPreview)

  val targets: Array<IAndroidTarget>
    get() = targetCollection.toTypedArray()

  private val targetCollection: Collection<IAndroidTarget>
    get() {
      val progress = LoggerProgressIndicator(javaClass)
      return sdkHandler.getAndroidTargetManager(progress).getTargets(progress)
    }

  fun getTargets(includeAddOns: Boolean): Array<IAndroidTarget> {
    val targets = targetCollection
    return if (includeAddOns) {
      targets.toTypedArray()
    } else {
      targets.filter { it.isPlatform }.toTypedArray()
    }
  }

  fun findTargetByApiLevel(apiLevel: String): IAndroidTarget? = targets.find { targetHasId(it, apiLevel) }

  fun findTargetByHashString(hashString: String): IAndroidTarget? {
    val progress = LoggerProgressIndicator(javaClass)
    return sdkHandler.getAndroidTargetManager(progress).getTargetFromHashString(hashString, progress)
  }

  companion object {
    private val ourCache: ConcurrentMap<String, AndroidSdkData> =
      CacheBuilder.newBuilder().softValues().build<String, AndroidSdkData>().asMap()

    @JvmStatic
    fun getSdkData(sdkLocation: Path): AndroidSdkData? {
      return getOrCreateSdkData(sdkLocation, checkValidity = true)
    }

    @JvmStatic
    @Deprecated("forceReparse is ignored", ReplaceWith("getSdkData(sdkLocation)"))
    fun getSdkData(sdkLocation: Path, @Suppress("UNUSED_PARAMETER") forceReparse: Boolean): AndroidSdkData? {
      return getSdkData(sdkLocation)
    }

    @JvmStatic
    fun getSdkData(sdkLocation: File): AndroidSdkData? {
      return getSdkData(sdkLocation.toPath())
    }

    @JvmStatic
    @Deprecated("forceReparse is ignored", ReplaceWith("getSdkData(sdkLocation)"))
    fun getSdkData(sdkLocation: File, @Suppress("UNUSED_PARAMETER") forceReparse: Boolean): AndroidSdkData? {
      return getSdkData(sdkLocation)
    }

    @JvmStatic
    fun getSdkDataWithoutValidityCheck(sdkLocation: Path): AndroidSdkData = getOrCreateSdkData(sdkLocation, checkValidity = false)!!

    // Used by standalone-render and legacy callers
    @JvmStatic fun getSdkDataWithoutValidityCheck(sdkLocation: File): AndroidSdkData = getSdkDataWithoutValidityCheck(sdkLocation.toPath())

    private fun getOrCreateSdkData(sdkLocation: Path, checkValidity: Boolean): AndroidSdkData? {
      val canonicalLocation =
        try {
          sdkLocation.toRealPath()
        } catch (ignore: IOException) {
          if (checkValidity) return null
          // We do not care about whether sdk exists or not, we are using the path as a key
          sdkLocation.toAbsolutePath().normalize()
        }
      val canonicalPath = canonicalLocation.toString()

      ourCache[canonicalPath]?.let {
        return it
      }

      if (checkValidity && !isValid(canonicalLocation)) {
        return null
      }

      val handler = AndroidSdkHandler.getInstance(AndroidLocationsSingleton, canonicalLocation)
      val manager = DeviceManagers.createDeviceManager(handler)
      val sdkData = AndroidSdkData(handler, manager)
      return ourCache.putIfAbsent(canonicalPath, sdkData) ?: sdkData
    }

    @JvmStatic fun getSdkData(sdkPath: String): AndroidSdkData? = getSdkData(Paths.get(sdkPath))

    private fun targetHasId(target: IAndroidTarget, id: String): Boolean {
      return id == target.version.apiString || id == target.versionName
    }
  }
}
