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
package com.android.tools.idea.gradle.project.build.output

import com.google.common.truth.Truth.assertThat
import com.intellij.build.events.MessageEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.jetbrains.plugins.gradle.execution.build.output.GradleOutputDispatcherFactory.TaskNameId
import org.junit.Test

class JavaLanguageLevelDeprecationOutputParserTest : BuildOutputParserTest() {

  @Test
  fun testWarning() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        warning: [options] source value 8 is obsolete and will be removed in a future release
        warning: [options] target value 8 is obsolete and will be removed in a future release
        warning: [options] To suppress warnings about obsolete options, use -Xlint:-options.
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has deprecated support for compiling with source/target compatibility version 8.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.WARNING,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has deprecated support for compiling with source/target compatibility version 8.

              <a href="set.java.toolchain.17">Set Java Toolchain to 17</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testWarningWithOtherExtraWarning() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        warning: [options] source value 8 is obsolete and will be removed in a future release
        warning: [options] target value 8 is obsolete and will be removed in a future release
        warning: [options] To suppress warnings about obsolete options, use -Xlint:-options.
        warning: someOtherWarning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has deprecated support for compiling with source/target compatibility version 8.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.WARNING,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has deprecated support for compiling with source/target compatibility version 8.

              <a href="set.java.toolchain.17">Set Java Toolchain to 17</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          ),
          ExpectedEvent(
            message = "someOtherWarning",
            isFileMessageEvent = false,
            isBuildIssueEvent = false,
            isDuplicateMessageAware = false,
            group = "Android Gradle Plugin",
            kind = MessageEvent.Kind.WARNING,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              someOtherWarning
              """
                .trimIndent(),
          ),
        ),
    )
  }

  @Test
  fun testWarningWithDifferentVersions() {
    // This seems to be unreal for now but maybe they will deprecate several versions at once in the future.
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        warning: [options] source value 7 is obsolete and will be removed in a future release
        warning: [options] target value 8 is obsolete and will be removed in a future release
        warning: [options] To suppress warnings about obsolete options, use -Xlint:-options.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has deprecated support for compiling with source/target compatibility version 7.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.WARNING,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has deprecated support for compiling with source/target compatibility version 7.

              <a href="set.java.toolchain.11">Set Java Toolchain to 11</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testWarningSingleLine() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        warning: [options] source value 8 is obsolete and will be removed in a future release
        warning: [options] To suppress warnings about obsolete options, use -Xlint:-options.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has deprecated support for compiling with source/target compatibility version 8.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.WARNING,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has deprecated support for compiling with source/target compatibility version 8.

              <a href="set.java.toolchain.17">Set Java Toolchain to 17</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testError() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        error: Source option 7 is no longer supported. Use 8 or later.
        error: Target option 7 is no longer supported. Use 8 or later.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 7.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 7.

              <a href="set.java.toolchain.11">Set Java Toolchain to 11</a>
              <a href="set.java.level.JDK_1_8.all">Change Java language level and jvmTarget to 8 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testOnlySourceError() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        error: Source option 7 is no longer supported. Use 8 or later.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 7.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 7.

              <a href="set.java.toolchain.11">Set Java Toolchain to 11</a>
              <a href="set.java.level.JDK_1_8.all">Change Java language level and jvmTarget to 8 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testErrorWithDifferentVersions() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        error: Source option 7 is no longer supported. Use 11 or later.
        error: Target option 8 is no longer supported. Use 11 or later.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 7.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 7.

              <a href="set.java.toolchain.11">Set Java Toolchain to 11</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testErrorWithDifferentOlderVersions() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        error: Source option 5 is no longer supported. Use 11 or later.
        error: Target option 6 is no longer supported. Use 11 or later.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 5.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 5.

              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testMixedErrorAndWarning() {
    parseOutput(
      parentEventId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
      gradleOutput =
        """
        error: Source option 7 is no longer supported. Use 8 or later.
        warning: [options] target value 8 is obsolete and will be removed in a future release
        warning: [options] To suppress warnings about obsolete options, use -Xlint:-options.
        line after the warning
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 7.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = "[root build id] > [Task :app:compileDebugAndroidTestJavaWithJavac]",
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 7.

              <a href="set.java.toolchain.11">Set Java Toolchain to 11</a>
              <a href="set.java.level.JDK_11.all">Change Java language level and jvmTarget to 11 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testErrorWithTaskNameId() {
    val taskNameId = TaskNameId(":app:compileDebugAndroidTestJavaWithJavac")
    parseOutput(
      parentEventId = taskNameId,
      gradleOutput =
        """
        error: Source option 6 is no longer supported. Use 7 or later.
        error: Target option 6 is no longer supported. Use 7 or later.
        """
          .trimIndent(),
      expectedEvents =
        listOf(
          ExpectedEvent(
            message = "Java compiler has removed support for compiling with source/target compatibility version 6.",
            isFileMessageEvent = false,
            isBuildIssueEvent = true,
            isDuplicateMessageAware = false,
            group = "Build Issues",
            kind = MessageEvent.Kind.ERROR,
            parentId = taskNameId,
            description =
              """
              Java compiler has removed support for compiling with source/target compatibility version 6.

              <a href="set.java.toolchain.8">Set Java Toolchain to 8</a>
              <a href="set.java.level.JDK_1_8.all">Change Java language level and jvmTarget to 8 in all modules if using a lower level.</a>
              <a href="PickLanguageLevelInPSD">Pick a different compatibility level...</a>
              <a href="open.gradle.jdk.settings">Pick a different JDK to run Gradle...</a>
              <a href="OpenBuildJdkInfoLinkQuickFix">More information...</a>
              """
                .trimIndent(),
          )
        ),
    )
  }

  @Test
  fun testErrorSuppressedOnRootReader() {
    val parser = FilteringJavacOutputParser()
    val lines =
      listOf(
        "error: Source option 6 is no longer supported. Use 7 or later.",
        "error: Target option 6 is no longer supported. Use 7 or later.",
        "error: some other javac error",
      )

    // ExternalSystemTaskId is the root build ID used by ExternalSystemOutputMessageDispatcherImpl
    // for non-task build output (not a TaskNameId): unsupported source/target errors are suppressed
    // while other javac errors are preserved.
    val rootBuildId = taskId
    val rootReader = LinesBuildOutputInstantReader(lines, rootBuildId)
    val rootConsumer = TestMessageEventConsumer()
    while (true) {
      val line = rootReader.readLine() ?: break
      assertThat(parser.parse(line, rootReader, rootConsumer)).isTrue()
    }
    assertThat(rootConsumer.messageEvents).hasSize(1)
    val rootEvent = rootConsumer.messageEvents.single() as MessageEvent
    assertThat(rootEvent.message).isEqualTo("some other javac error")
    assertThat(rootEvent.group).isEqualTo("Compiler")
    assertThat(rootEvent.kind).isEqualTo(MessageEvent.Kind.ERROR)
    assertThat(rootEvent.parentId).isEqualTo(rootBuildId)

    // For TaskNameId (task-level output), FilteringJavacOutputParser does not suppress them.
    val taskNameId = TaskNameId(":app:compileDebugJavaWithJavac")
    val taskReader = LinesBuildOutputInstantReader(lines, taskNameId)
    val taskConsumer = TestMessageEventConsumer()
    while (true) {
      val line = taskReader.readLine() ?: break
      assertThat(parser.parse(line, taskReader, taskConsumer)).isTrue()
    }
    assertThat(taskConsumer.messageEvents.map { it.message })
      .containsExactly(
        "Source option 6 is no longer supported. Use 7 or later.",
        "Target option 6 is no longer supported. Use 7 or later.",
        "some other javac error",
      )
      .inOrder()
    assertThat(taskConsumer.messageEvents.map { it.parentId }.distinct()).containsExactly(taskNameId)
  }

  @Test
  fun testFilteringJavacOutputParserConcurrentTaskAndRootReaders() {
    val parser = FilteringJavacOutputParser()
    val rootBuildId = taskId
    val taskNameId = TaskNameId(":app:compileDebugJavaWithJavac")
    val lines =
      listOf(
        "error: Source option 6 is no longer supported. Use 7 or later.",
        "error: Target option 6 is no longer supported. Use 7 or later.",
        "error: some other javac error",
      )
    val iterations = 200
    val startLatch = CountDownLatch(1)
    val failure = AtomicReference<Throwable?>()
    val taskConsumer = TestMessageEventConsumer()
    val rootConsumer = TestMessageEventConsumer()

    val taskThread = Thread {
      try {
        assertThat(startLatch.await(5, TimeUnit.SECONDS)).isTrue()
        repeat(iterations) {
          val reader = LinesBuildOutputInstantReader(lines, taskNameId)
          while (true) {
            val line = reader.readLine() ?: break
            assertThat(parser.parse(line, reader, taskConsumer)).isTrue()
          }
        }
      } catch (t: Throwable) {
        failure.compareAndSet(null, t)
      }
    }
    val rootThread = Thread {
      try {
        assertThat(startLatch.await(5, TimeUnit.SECONDS)).isTrue()
        repeat(iterations) {
          val reader = LinesBuildOutputInstantReader(lines, rootBuildId)
          while (true) {
            val line = reader.readLine() ?: break
            assertThat(parser.parse(line, reader, rootConsumer)).isTrue()
          }
        }
      } catch (t: Throwable) {
        failure.compareAndSet(null, t)
      }
    }

    taskThread.start()
    rootThread.start()
    startLatch.countDown()
    taskThread.join(10_000)
    rootThread.join(10_000)
    assertThat(taskThread.isAlive).isFalse()
    assertThat(rootThread.isAlive).isFalse()
    failure.get()?.let { throw it }

    assertThat(taskConsumer.messageEvents).hasSize(3 * iterations)
    assertThat(taskConsumer.messageEvents.map { it.parentId }.distinct()).containsExactly(taskNameId)
    assertThat(rootConsumer.messageEvents).hasSize(iterations)
    assertThat(rootConsumer.messageEvents.map { it.message }.distinct()).containsExactly("some other javac error")
    assertThat(rootConsumer.messageEvents.map { it.parentId }.distinct()).containsExactly(rootBuildId)
  }
}
