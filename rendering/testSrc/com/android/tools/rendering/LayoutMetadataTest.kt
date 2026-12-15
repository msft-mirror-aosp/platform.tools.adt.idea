/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.tools.rendering

import com.android.SdkConstants.FQCN_GRID_VIEW
import com.android.SdkConstants.FQCN_LIST_VIEW
import com.android.SdkConstants.FQCN_SPINNER
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class LayoutMetadataTest {

  /**
   * Defines empty classes from `name to superName` pairs (binary names, e.g. `android.widget.Spinner`), child-first, so that the stubs of
   * framework classes such as `android.widget.Spinner` are used even when layoutlib provides the real ones.
   */
  private class StubClassLoader(private val classes: Map<String, String>) : ClassLoader(StubClassLoader::class.java.classLoader) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      val superName = classes[name] ?: return super.loadClass(name, resolve)
      synchronized(getClassLoadingLock(name)) {
        findLoadedClass(name)?.let {
          return it
        }
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, superName.replace('.', '/'), null)
        writer.visitEnd()
        val bytes = writer.toByteArray()
        return defineClass(name, bytes, 0, bytes.size)
      }
    }
  }

  private val loader =
    StubClassLoader(
      mapOf(
        "android.view.View" to "java.lang.Object",
        "android.widget.TextView" to "android.view.View",
        FQCN_SPINNER to "android.view.View",
        FQCN_GRID_VIEW to "android.view.View",
        FQCN_LIST_VIEW to "android.view.View",
        "androidx.appcompat.widget.AppCompatSpinner" to FQCN_SPINNER,
        "android.support.v7.widget.AppCompatSpinner" to FQCN_SPINNER,
        "com.example.MySpinner" to "android.support.v7.widget.AppCompatSpinner",
        "android.support.v7.widget.AppCompatTextView" to "android.widget.TextView",
        "android.support.example.SupportGridView" to FQCN_GRID_VIEW,
        "android.support.example.SupportListAdapterView" to FQCN_LIST_VIEW,
      )
    )

  private fun listAdapterViewFqcn(className: String): String? = LayoutMetadata.getListAdapterViewFqcn(loader.loadClass(className))

  @Test
  fun frameworkAdapterViews_areTheirOwnListAdapterView() {
    assertThat(listAdapterViewFqcn(FQCN_SPINNER)).isEqualTo(FQCN_SPINNER)
    assertThat(listAdapterViewFqcn(FQCN_GRID_VIEW)).isEqualTo(FQCN_GRID_VIEW)
    assertThat(listAdapterViewFqcn(FQCN_LIST_VIEW)).isEqualTo(FQCN_LIST_VIEW)
  }

  @Test
  fun frameworkViewsOtherThanAdapterViews_haveNoListAdapterView() {
    assertThat(listAdapterViewFqcn("android.widget.TextView")).isNull()
  }

  @Test
  fun androidxSubclasses_findTheirFrameworkAdapterView() {
    assertThat(listAdapterViewFqcn("androidx.appcompat.widget.AppCompatSpinner")).isEqualTo(FQCN_SPINNER)
  }

  @Test
  fun supportLibrarySubclasses_findTheirFrameworkAdapterView() {
    assertThat(listAdapterViewFqcn("android.support.v7.widget.AppCompatSpinner")).isEqualTo(FQCN_SPINNER)
    assertThat(listAdapterViewFqcn("android.support.example.SupportGridView")).isEqualTo(FQCN_GRID_VIEW)
    assertThat(listAdapterViewFqcn("android.support.example.SupportListAdapterView")).isEqualTo(FQCN_LIST_VIEW)
  }

  // Covers getListAdapterViewFqcn hierarchy walking only; LayoutlibCallbackImpl.isWithinIllegalParent
  // still filters out custom app subclasses outside android.*/androidx.* for default bindings.
  @Test
  fun appSubclassesOfSupportLibraryViews_findTheirFrameworkAdapterView() {
    assertThat(listAdapterViewFqcn("com.example.MySpinner")).isEqualTo(FQCN_SPINNER)
  }

  @Test
  fun supportLibraryViewsOtherThanAdapterViews_haveNoListAdapterView() {
    assertThat(listAdapterViewFqcn("android.support.v7.widget.AppCompatTextView")).isNull()
  }
}
