/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.gradle.project.sync.errors.runsGradleErrors

import com.android.SdkConstants
import com.android.tools.idea.gradle.project.sync.snapshots.AndroidCoreTestProject
import com.android.tools.idea.gradle.project.sync.snapshots.TestProjectDefinition.Companion.prepareTestProject
import com.google.common.truth.Truth
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.intellij.build.BuildConsoleUtils
import com.intellij.build.events.BuildIssueEvent
import com.intellij.build.events.FailureResult
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.MessageEvent
import org.junit.Test

class NoVariantsFoundSyncFailureTest : AbstractSyncFailureIntegrationTest() {

  @Test
  fun testNoVariantsFoundFailure() {
    val preparedProject = projectRule.prepareTestProject(AndroidCoreTestProject.SIMPLE_APPLICATION)

    val buildFile = preparedProject.root.resolve("app").resolve(SdkConstants.FN_BUILD_GRADLE)
    buildFile.appendText(
      """

      androidComponents {
          beforeVariants(selector().all()) {
              enable = false
          }
      }
      """
        .trimIndent()
    )

    val isResilientSync = isResilientSyncEnabled
    val expectedPrefix =
      "No variants found for ':app'. Check ${buildFile.absolutePath} to ensure at least one variant exists and address any sync warnings and errors."

    runSyncAndCheckGeneralFailure(
      preparedProject = preparedProject,
      verifySyncViewEvents = { _, buildEvents ->
        if (isResilientSync) {
          // Resilient sync streams NO_VARIANTS_FOUND per project instead of aborting the whole build via IdeAndroidSyncError,
          // and NoVariantsFoundIssueChecker turns it into a streamed BuildIssueEvent (so FinishBuildEvent has no failures).
          expect.that(buildEvents.filterIsInstance<MessageEvent>().filterNot { it is BuildIssueEvent }).isEmpty()
          buildEvents.filterIsInstance<BuildIssueEvent>().let { issues ->
            expect.that(issues).hasSize(1)
            issues.firstOrNull()?.issue?.let {
              expect.that(it.title).isEqualTo("No variants found for ':app'")
              expect.that(it.description).startsWith(expectedPrefix)
            }
          }
          expect.that(buildEvents.finishEventFailures()).isEmpty()
        } else {
          // Non-resilient sync throws AndroidSyncException on the IDE side, which AndroidGradleProjectResolver converts
          // into a plain ExternalSystemException attached to FinishBuildEvent rather than a BuildIssueEvent.
          expect.that(buildEvents.filterIsInstance<MessageEvent>()).isEmpty()
          expect.that(buildEvents.filterIsInstance<BuildIssueEvent>()).isEmpty()
          buildEvents.filterIsInstance<FinishBuildEvent>().single().let { finishBuildEvent ->
            (finishBuildEvent.result as FailureResult).failures.let { failures ->
              expect.that(failures).hasSize(1)
              failures.firstOrNull()?.let {
                expect.that(BuildConsoleUtils.getMessageTitle(it.message!!)).isEqualTo("No variants found for ':app'")
                expect.that(it.message).startsWith(expectedPrefix)
              }
            }
          }
        }
      },
      verifyFailureReported = {
        expect
          .that(it.gradleFailureDetails.detectedGradleSyncFailuresList)
          .isEqualTo(listOf(AndroidStudioEvent.GradleSyncFailure.ANDROID_SYNC_NO_VARIANTS_FOUND))
        expect.that(it.buildOutputWindowStats.buildErrorMessagesList).isEmpty()
        // This failure is thrown during model building, but it is passed with the models instead of failing the build,
        // Thus we have successful build but failed Sync.
        expect
          .that(it.gradleSyncStats.printPhases())
          .isEqualTo(
            """
            SUCCESS : SYNC_TOTAL/GRADLE_CONFIGURE_ROOT_BUILD
            SUCCESS : SYNC_TOTAL/GRADLE_RUN_MAIN_TASKS/GRADLE_RUN_WORK
            SUCCESS : SYNC_TOTAL/GRADLE_RUN_MAIN_TASKS
            FAILURE : SYNC_TOTAL
            """
              .trimIndent()
          )
        val expectedFailureDetails =
          if (isResilientSync) {
            // Resilient sync streams the failure and throws IntelliJ's ExternalSystemPartialResolutionException
            // so partial models for healthy siblings are still applied, instead of throwing AndroidSyncException.
            RESILIENT_SYNC_FAILURE_DETAILS
          } else {
            // Non-resilient sync aborts via root IdeAndroidSyncError -> AndroidSyncException.
            """
            failure {
              error {
                exception: com.android.tools.idea.gradle.project.sync.AndroidSyncException
                  at: [0]com.android.tools.idea.gradle.project.sync.IdeAndroidModelsKt#ideAndroidSyncErrorToException
              }
            }
            """
              .trimIndent()
          }
        Truth.assertThat(it.gradleFailureDetails.toTestString()).isEqualTo(expectedFailureDetails)
      },
    )
  }
}
