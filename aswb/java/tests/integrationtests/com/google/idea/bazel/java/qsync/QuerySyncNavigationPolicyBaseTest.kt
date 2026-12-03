/*
 * Copyright 2026 The Bazel Authors. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.idea.bazel.java.qsync

import com.google.common.truth.Truth.assertThat
import com.google.idea.blaze.base.BlazeIntegrationTestCase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.FileIndexFacade
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.impl.compiled.ClsClassImpl
import com.intellij.psi.impl.compiled.ClsFieldImpl
import com.intellij.psi.impl.compiled.ClsFileImpl
import com.intellij.psi.impl.compiled.ClsMethodImpl
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PsiTestUtil
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/** Integration tests for [QuerySyncNavigationPolicyBase]. */
@RunWith(JUnit4::class)
class QuerySyncNavigationPolicyBaseTest : BlazeIntegrationTestCase() {

  private lateinit var tempDir: Path
  private lateinit var fixtureDisposable: Disposable
  private var previousModuleSdk: Sdk? = null
  private var moduleSdkReplaced = false
  private lateinit var srcFile: PsiJavaFile
  private lateinit var clsFile: ClsFileImpl
  private lateinit var srcFlagClass: PsiClass
  private lateinit var clsFlagClass: ClsClassImpl
  private lateinit var policy: QuerySyncNavigationPolicyBase

  @Before
  fun setUpFixture() {
    // Disposed in @After, before the base class tears down the shared light module, so the library
    // and JDK are removed while their order entries still exist. Parented to testRootDisposable as
    // a safety net if @After cleanup fails.
    fixtureDisposable = Disposer.newDisposable(testRootDisposable, "QuerySyncNavigationPolicyBaseTest")
    tempDir = Files.createTempDirectory("qsync-nav-policy-test")
    VfsRootAccess.allowRootAccess(fixtureDisposable, tempDir.toString())

    val srcRoot = tempDir.resolve("src")
    val classesDir = tempDir.resolve("classes")
    Files.createDirectories(classesDir)

    val transitiveDepSource =
      writeJavaSource(
        srcRoot,
        "com/other/TransitiveDep.java",
        """
        package com.other;

        public class TransitiveDep {}
        """
          .trimIndent(),
      )
    val sameSimpleNameDepSource =
      writeJavaSource(
        srcRoot,
        "com/another/TransitiveDep.java",
        """
        package com.another;

        public class TransitiveDep {}
        """
          .trimIndent(),
      )
    val otherInnerASource =
      writeJavaSource(
        srcRoot,
        "com/other/InnerA.java",
        """
        package com.other;

        public class InnerA {}
        """
          .trimIndent(),
      )
    val externalTypeSource =
      writeJavaSource(
        srcRoot,
        "com/example/ExternalType.java",
        """
        package com.example;

        public class ExternalType {}
        """
          .trimIndent(),
      )
    val flagSource =
      writeJavaSource(
        srcRoot,
        "com/example/Flag.java",
        """
        package com.example;

        import com.other.TransitiveDep;
        import java.util.List;

        public class Flag<T> {
          public static final String CONSTANT = "value";

          public interface FlagValueSupplier<V> {}

          public interface KeyValueHandler {}

          public static class InnerA {}

          public static class InnerB {}

          public static class Base {
            public static class Nested {}
          }

          public static class Sub extends Base {}

          public class NonStaticInner {
            public NonStaticInner(InnerA a) {}
          }

          public static class Checker {
            public void forConstantValue(Flag<?> flag, Object value) {}
          }

          public Flag() {}

          public Flag(InnerA a) {}

          public Flag(InnerB b) {}

          public T getNonNull() {
            return null;
          }

          public void withExternal(ExternalType ext, T value) {}

          public void primitiveMethod(int count, String label) {}

          public T orElseGet(FlagValueSupplier<T> supplier) {
            return null;
          }

          public void emit(T value, KeyValueHandler handler) {}

          public void emit(String value, KeyValueHandler handler) {}

          public void acceptSelf(Flag<T> other) {}

          public void withPackagePrivate(PackagePrivateHelper helper) {}

          public void overloaded(InnerA a) {}

          public void overloaded(InnerB b) {}

          public void overloaded(String s) {}

          public void overloaded(int n) {}

          public void overloaded(InnerA[] arr) {}

          public void overloaded(InnerB[] arr) {}

          public void overloaded(InnerA[][] matrix) {}

          public void varargsNested(InnerA... items) {}

          @SafeVarargs
          public final void varargsGeneric(T... items) {}

          public void withListOfNested(List<InnerA> list) {}

          public <U extends KeyValueHandler> void boundedTypeParam(U handler) {}

          public <U extends InnerA & Runnable> void boundedOverload(U value) {}

          public <U extends InnerB & Runnable> void boundedOverload(U value) {}

          public void withInheritedNested(Sub.Nested nested) {}

          public void withNonStaticInner(NonStaticInner inner) {}

          public void withUnresolvedAndNested(TransitiveDep dep, InnerA a) {}

          public void unresolvedOverload(TransitiveDep dep) {}

          public void unresolvedOverload(com.another.TransitiveDep dep) {}

          public void reversedUnresolvedOverload(com.another.TransitiveDep dep) {}

          public void reversedUnresolvedOverload(TransitiveDep dep) {}

          public void nestedVsUnresolvedOverload(com.other.InnerA a) {}

          public void nestedVsUnresolvedOverload(InnerA a) {}
        }

        class PackagePrivateHelper {}
        """
          .trimIndent(),
      )

    compileJavaSources(classesDir, listOf(transitiveDepSource, sameSimpleNameDepSource, otherInnerASource, externalTypeSource, flagSource))

    val jarPath = tempDir.resolve("test-lib.jar")
    createJar(classesDir, jarPath) { relativePath -> relativePath.startsWith("com/example/") }

    previousModuleSdk = ModuleRootManager.getInstance(testFixture.module).sdk
    val javaHome = checkNotNull(System.getProperty("java.home"))
    VfsRootAccess.allowRootAccess(fixtureDisposable, javaHome)
    val testJdk = JavaSdk.getInstance().createJdk("qsync-nav-test-jdk", javaHome, false)
    WriteAction.run<RuntimeException> { ProjectJdkTable.getInstance().addJdk(testJdk, fixtureDisposable) }
    ModuleRootModificationUtil.setModuleSdk(testFixture.module, testJdk)
    moduleSdkReplaced = true

    PsiTestUtil.addLibrary(
      fixtureDisposable,
      testFixture.module,
      "qsync-nav-policy-test-lib",
      tempDir.toString(),
      jarPath.fileName.toString(),
    )

    val allScope = GlobalSearchScope.allScope(project)
    assertThat(JavaPsiFacade.getInstance(project).findClass("java.lang.String", allScope)).isNotNull()
    assertThat(JavaPsiFacade.getInstance(project).findClass("com.other.TransitiveDep", allScope)).isNull()
    assertThat(JavaPsiFacade.getInstance(project).findClass("com.another.TransitiveDep", allScope)).isNull()

    val srcVirtualFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(flagSource))
    val clsVirtualFile = checkNotNull(JarFileSystem.getInstance().refreshAndFindFileByPath("${jarPath}!/com/example/Flag.class"))

    // Verify out-of-project source setup: source is outside project/library source roots while
    // compiled class resides in library classes.
    val fileIndex = FileIndexFacade.getInstance(project)
    assertThat(fileIndex.isInSource(srcVirtualFile)).isFalse()
    assertThat(fileIndex.isInLibraryClasses(srcVirtualFile)).isFalse()
    assertThat(fileIndex.isInLibraryClasses(clsVirtualFile)).isTrue()

    val psiManager = PsiManager.getInstance(project)
    srcFile = checkNotNull(psiManager.findFile(srcVirtualFile) as? PsiJavaFile)
    clsFile = checkNotNull(psiManager.findFile(clsVirtualFile) as? ClsFileImpl)
    srcFlagClass = srcFile.classes.first { it.name == "Flag" }
    clsFlagClass = clsFile.classes.first { it.name == "Flag" } as ClsClassImpl

    policy =
      object : QuerySyncNavigationPolicyBase {
        override fun getNavigationElement(clsFile: ClsFileImpl): PsiElement? {
          return if (clsFile.virtualFile == this@QuerySyncNavigationPolicyBaseTest.clsFile.virtualFile) {
            srcFile
          } else {
            null
          }
        }
      }
  }

  @After
  fun tearDownFixture() {
    try {
      if (moduleSdkReplaced) {
        ModuleRootModificationUtil.setModuleSdk(testFixture.module, previousModuleSdk)
      }
    } finally {
      try {
        if (::fixtureDisposable.isInitialized) {
          Disposer.dispose(fixtureDisposable)
        }
      } finally {
        if (::tempDir.isInitialized) {
          tempDir.toFile().deleteRecursively()
        }
      }
    }
  }

  @Test
  fun navigatesToClassFieldAndExternalParamMethods() {
    assertThat(policy.getNavigationElement(clsFlagClass)).isSameAs(srcFlagClass)

    val clsField = clsFlagClass.findFieldByName("CONSTANT", false) as ClsFieldImpl
    assertThat(policy.getNavigationElement(clsField)).isSameAs(srcFlagClass.findFieldByName("CONSTANT", false))

    assertNavigatesToSource(clsFlagClass, srcFlagClass, "getNonNull")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withExternal")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "primitiveMethod")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withListOfNested")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "varargsGeneric")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "Flag") { it.isConstructor && it.parameterList.parametersCount == 0 }
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "overloaded") {
      it.parameterList.parameters[0].type.canonicalText == "java.lang.String"
    }
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "overloaded") { it.parameterList.parameters[0].type.canonicalText == "int" }
  }

  @Test
  fun navigatesToSameFileNestedParameterMethods() {
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "orElseGet")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "emit") { it.parameterList.parameters[0].type.presentableText == "T" }
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "emit") {
      it.parameterList.parameters[0].type.canonicalText == "java.lang.String"
    }
  }

  @Test
  fun navigatesToSelfTypeAndPackagePrivateSameFileParameterMethods() {
    val clsChecker = clsFlagClass.findInnerClassByName("Checker", false) as ClsClassImpl
    val srcChecker = checkNotNull(srcFlagClass.findInnerClassByName("Checker", false))
    assertNavigatesToSource(clsChecker, srcChecker, "forConstantValue")

    assertNavigatesToSource(clsFlagClass, srcFlagClass, "acceptSelf")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withPackagePrivate")
  }

  @Test
  fun navigatesToSameFileOverloadsArraysVarargsAndConstructors() {
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "overloaded", "com.example.Flag.InnerA")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "overloaded", "com.example.Flag.InnerB")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "overloaded", "com.example.Flag.InnerA[]")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "overloaded", "com.example.Flag.InnerB[]")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "overloaded", "com.example.Flag.InnerA[][]")

    assertNavigatesToSource(clsFlagClass, srcFlagClass, "varargsNested")

    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "Flag", "com.example.Flag.InnerA")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "Flag", "com.example.Flag.InnerB")

    val clsNonStaticInner = clsFlagClass.findInnerClassByName("NonStaticInner", false) as ClsClassImpl
    val srcNonStaticInner = checkNotNull(srcFlagClass.findInnerClassByName("NonStaticInner", false))
    assertNavigatesToSource(clsNonStaticInner, srcNonStaticInner, "NonStaticInner")
  }

  @Test
  fun navigatesToBoundedTypeParamsInheritedNestedNonStaticInnerAndUnresolvedDeps() {
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "boundedTypeParam")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "boundedOverload") {
      it.typeParameters[0].extendsListTypes[0].canonicalText == "com.example.Flag.InnerA"
    }
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "boundedOverload") {
      it.typeParameters[0].extendsListTypes[0].canonicalText == "com.example.Flag.InnerB"
    }
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withInheritedNested")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withNonStaticInner")
    assertNavigatesToSource(clsFlagClass, srcFlagClass, "withUnresolvedAndNested")
  }

  @Test
  fun prefersExactQualifiedNameOverSimpleNameForUnresolvedOverloads() {
    assertUnresolvedOverloadsNavigateExactly("unresolvedOverload")
  }

  @Test
  fun prefersExactQualifiedNameOverSimpleNameForReversedUnresolvedOverloads() {
    assertUnresolvedOverloadsNavigateExactly("reversedUnresolvedOverload")
  }

  @Test
  fun prefersSameFileNestedTypeOverUnresolvedTypeWithSameSimpleName() {
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "nestedVsUnresolvedOverload", "com.example.Flag.InnerA")
    assertNavigatesToSourceByFirstParam(clsFlagClass, srcFlagClass, "nestedVsUnresolvedOverload", "com.other.InnerA")
  }

  private fun assertUnresolvedOverloadsNavigateExactly(name: String) {
    val clsOverloads = clsFlagClass.findMethodsByName(name, false)
    val clsOther = clsOverloads.single { it.parameterList.parameters[0].type.canonicalText == "com.other.TransitiveDep" } as ClsMethodImpl
    val clsAnother =
      clsOverloads.single { it.parameterList.parameters[0].type.canonicalText == "com.another.TransitiveDep" } as ClsMethodImpl
    val srcOverloads = srcFlagClass.findMethodsByName(name, false)
    val srcSimpleName = srcOverloads.single { it.parameterList.parameters[0].type.canonicalText == "TransitiveDep" }
    val srcQualified = srcOverloads.single { it.parameterList.parameters[0].type.canonicalText == "com.another.TransitiveDep" }

    assertThat(policy.getNavigationElement(clsAnother)).isSameAs(srcQualified)
    assertThat(policy.getNavigationElement(clsOther)).isSameAs(srcSimpleName)
  }

  private fun assertNavigatesToSource(
    clsClass: ClsClassImpl,
    srcClass: PsiClass,
    name: String,
    predicate: (PsiMethod) -> Boolean = { true },
  ) {
    val clsMethod = clsClass.findMethodsByName(name, false).single(predicate) as ClsMethodImpl
    val expectedSrcMethod = srcClass.findMethodsByName(name, false).single(predicate)
    assertThat(policy.getNavigationElement(clsMethod)).isSameAs(expectedSrcMethod)
  }

  private fun assertNavigatesToSourceByFirstParam(
    clsClass: ClsClassImpl,
    srcClass: PsiClass,
    name: String,
    firstParamCanonicalText: String,
  ) {
    assertNavigatesToSource(clsClass, srcClass, name) {
      it.parameterList.parametersCount > 0 && it.parameterList.parameters[0].type.canonicalText == firstParamCanonicalText
    }
  }

  private fun writeJavaSource(srcRoot: Path, relativePath: String, content: String): Path {
    val path = srcRoot.resolve(relativePath)
    Files.createDirectories(path.parent)
    Files.writeString(path, content)
    return path
  }

  private fun compileJavaSources(outputDir: Path, sources: List<Path>) {
    val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler()) { "System Java compiler unavailable" }
    compiler.getStandardFileManager(null, null, null).use { fileManager ->
      val compilationUnits = fileManager.getJavaFileObjectsFromPaths(sources)
      val task =
        compiler.getTask(
          null,
          fileManager,
          null,
          listOf("-d", outputDir.toString()),
          null,
          compilationUnits,
        )
      assertThat(task.call()).isTrue()
    }
  }

  private fun createJar(classesDir: Path, jarPath: Path, include: (String) -> Boolean) {
    JarOutputStream(FileOutputStream(jarPath.toFile())).use { jar ->
      Files.walk(classesDir).use { paths ->
        paths
          .filter { Files.isRegularFile(it) }
          .sorted()
          .forEach { file ->
            val entryName = classesDir.relativize(file).toString().replace('\\', '/')
            if (include(entryName)) {
              jar.putNextEntry(JarEntry(entryName))
              jar.write(Files.readAllBytes(file))
              jar.closeEntry()
            }
          }
      }
    }
  }
}
