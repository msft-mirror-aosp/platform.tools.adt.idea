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
package com.android.tools.idea.gradle.project.build.invoker

import com.android.testutils.AssumeUtil
import com.android.testutils.VirtualTimeScheduler
import com.android.testutils.waitForCondition
import com.android.tools.analytics.TestUsageTracker
import com.android.tools.analytics.UsageTracker
import com.android.tools.idea.gradle.project.build.events.GradleErrorQuickFixProvider
import com.android.tools.idea.gradle.project.sync.idea.issues.DescribedBuildIssueQuickFix
import com.android.tools.idea.project.hyperlink.SyncMessageHyperlink
import com.android.tools.idea.project.messages.SyncMessage
import com.android.tools.idea.testing.AndroidProjectRule
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.BuildErrorMessage
import com.google.wireless.android.sdk.stats.BuildErrorMessage.ErrorType.AAPT
import com.google.wireless.android.sdk.stats.BuildErrorMessage.ErrorType.CLANG
import com.google.wireless.android.sdk.stats.BuildErrorMessage.ErrorType.UNKNOWN_ERROR_TYPE
import com.google.wireless.android.sdk.stats.BuildErrorMessage.ErrorType.XML_PARSER
import com.google.wireless.android.sdk.stats.BuildErrorMessage.FileType.PROJECT_FILE
import com.google.wireless.android.sdk.stats.BuildErrorMessage.FileType.UNKNOWN_FILE_TYPE
import com.intellij.build.BuildProgressListener
import com.intellij.build.BuildTreeConsoleView
import com.intellij.build.BuildTreeNode
import com.intellij.build.BuildViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FinishEventImpl
import com.intellij.build.events.impl.StartEventImpl
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.execution.impl.ConsoleViewImpl
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.execution.ui.unwrapDelegate
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.assertion.BuildViewAssertions
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BuildViewTestFixture
import com.intellij.testFramework.registerExtension
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.tree.TreeUtil
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Predicate
import javax.swing.tree.DefaultMutableTreeNode
import junit.framework.TestCase.assertEquals
import org.jetbrains.android.AndroidTestBase
import org.jetbrains.annotations.SystemIndependent
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameter
import org.junit.runners.Parameterized.Parameters
import org.mockito.Mock
import org.mockito.MockitoAnnotations

@RunWith(Parameterized::class)
class BuildOutputParsersIntegrationTest {

  companion object {
    @JvmStatic @Parameters(name = "additionalQuickfixProviderAvailable={0}") fun parameters() = listOf(arrayOf(true), arrayOf(false))
  }

  @Parameter @JvmField var additionalQuickfixProviderAvailable: Boolean? = null

  @get:Rule val projectRule = AndroidProjectRule.onDisk()

  private lateinit var testDataPath: String

  private lateinit var basePath: String
  private lateinit var myTaskId: ExternalSystemTaskId

  private lateinit var scheduler: VirtualTimeScheduler
  private lateinit var myTracker: TestUsageTracker
  private lateinit var buildViewTestFixture: BuildViewTestFixture

  @Mock private lateinit var myFileDocumentManager: FileDocumentManager

  @Before
  fun setUp() {
    testDataPath = AndroidTestBase.getModulePath("project-system-gradle") + "/testData/buildOutput"
    MockitoAnnotations.initMocks(this)
    scheduler = VirtualTimeScheduler()
    myTracker = TestUsageTracker(scheduler)
    UsageTracker.setWriterForTest(myTracker)

    basePath = FileUtil.toSystemDependentName(projectRule.project.basePath!!)
    myTaskId = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, projectRule.project)

    buildViewTestFixture = BuildViewTestFixture(projectRule.project)
    buildViewTestFixture.setUp()

    val gradleErrorQuickFixProvider =
      object : GradleErrorQuickFixProvider {
        override fun createBuildIssueAdditionalQuickFix(
          buildEvent: BuildEvent,
          taskId: ExternalSystemTaskId,
        ): DescribedBuildIssueQuickFix? {
          if (additionalQuickfixProviderAvailable != true) return null
          if (buildEvent !is MessageEvent) return null
          return object : DescribedBuildIssueQuickFix {
            override val description: String
              get() = "Additional quickfix link"

            override val id: String
              get() = "com.plugin.gradle.quickfix"
          }
        }

        override fun createSyncMessageAdditionalLink(
          syncMessage: SyncMessage,
          affectedModules: List<Module>,
          buildFileMap: Map<Module, VirtualFile>,
          rootProjectPath: @SystemIndependent String,
        ): SyncMessageHyperlink? {
          error("Should not be called in this test")
        }
      }
    ApplicationManager.getApplication()
      .registerExtension(GradleErrorQuickFixProvider.EP_NAME, gradleErrorQuickFixProvider, projectRule.testRootDisposable)
  }

  @After
  fun tearDown() {
    if (::buildViewTestFixture.isInitialized) buildViewTestFixture.tearDown()
    myTracker.close()
    UsageTracker.cleanAfterTesting()
  }

  /**
   * A chunk of Gradle stdout delivered via a single `buildListener.onTaskOutput(..., STDOUT)` call.
   *
   * When [waitCondition] is non-null, [replayGradleOutput] waits until [waitCondition] returns `true` for the [BuildEvent]s delivered to
   * [BuildViewManager] so far before sending the next chunk. This is needed when testing interleaved output that repeats a `> Task :`
   * header for the same task: `GradleOutputMessageDispatcher` spawns a separate `Dispatchers.IO` reader coroutine for each `> Task :`
   * header, so sending both chunks in one burst would allow the second chunk's coroutine to run ahead of the first chunk's coroutine.
   */
  private class OutputChunk(val output: String, val waitCondition: ((List<BuildEvent>) -> Boolean)? = null)

  private fun replayGradleOutput(myTaskId: ExternalSystemTaskId, outputChunks: List<OutputChunk>, exception: Exception?) {
    val myRequest = GradleBuildInvoker.Request.builder(projectRule.project, File(basePath)).setTaskId(myTaskId).build()
    val buildListener =
      GradleBuildInvokerImpl.Companion.createBuildTaskListenerForTests(projectRule.project, myFileDocumentManager, myRequest, "")
    val finishBuildEventDelivered = CountDownLatch(1)
    val deliveredEvents = CopyOnWriteArrayList<BuildEvent>()
    val listenerDisposable = Disposer.newDisposable(projectRule.testRootDisposable)
    try {
      buildListener.onStart(basePath, myTaskId)
      // Attach after onStart so this listener runs after BuildOutputErrorsListener (registered by
      // BuildOutputParserManager.onBuildStart) in AbstractViewManager.onEvent's FIFO listener list.
      projectRule.project
        .getService(BuildViewManager::class.java)
        .addListener(
          BuildProgressListener { buildId, event ->
            if (buildId == myTaskId) {
              deliveredEvents.add(event)
              if (event is FinishBuildEvent) {
                finishBuildEventDelivered.countDown()
              }
            }
          },
          listenerDisposable,
        )
      // Wait for MultipleBuildsViewImpl's StartBuildEvent EDT initialization to finish: a caller
      // seeing myContent == null can append to myPostponedRunnables after EDT copies it, so
      // myPostponedRunnables.clear() drops task StartEvent/FinishEvent or parser events.
      runInEdtAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
      assertThat(projectRule.project.getService(BuildViewManager::class.java).getBuildView(myTaskId)).isNotNull()
      // StartEvent and FinishEvent per task are still required even though GradleOutputMessageDispatcher creates
      // task readers directly from `> Task :` stdout lines:
      // 1. GradleOutputMessageDispatcher defers TaskNameId-parented events in `deferredTaskEvents` until a matching
      //    StartEvent arrives to map TaskNameId -> taskEventId.
      // 2. BuildTreeConsoleView uses StartEvent/FinishEvent to create the task nodes and their pass/fail status in
      //    expectedTreeStructure.
      // Real Gradle Tooling API emits one StartEvent and one FinishEvent (with the final status) per task execution,
      // even when interleaved console output repeats `> Task :sameTask` headers across chunks.
      val taskLinesByTaskName = LinkedHashMap<String, String>()
      outputChunks
        .asSequence()
        .flatMap { it.output.lineSequence() }
        .forEach { line ->
          if (line.startsWith("> Task :")) {
            val taskName = line.removePrefix("> Task ").substringBefore(' ')
            taskLinesByTaskName[taskName] = line
          }
        }
      taskLinesByTaskName.forEach { (taskName, lastLine) ->
        val eventId = "[root build id] > [Task $taskName]"
        // See org.jetbrains.plugins.gradle.service.execution.GradleProgressEventConverter.convertTaskProgressEventResult for real
        // conversion
        val result =
          when {
            lastLine.endsWith(" FAILED") -> FailureResultImpl(null, null)
            lastLine.endsWith(" UP-TO-DATE") -> SuccessResultImpl(/* isUpToDate= */ true)
            else -> SuccessResultImpl(/* isUpToDate= */ false)
          }
        buildListener.onStatusChange(
          ExternalSystemBuildEvent(myTaskId, StartEventImpl(eventId, myTaskId, System.currentTimeMillis(), taskName))
        )
        buildListener.onStatusChange(
          ExternalSystemBuildEvent(myTaskId, FinishEventImpl(eventId, myTaskId, System.currentTimeMillis(), taskName, result))
        )
      }
      outputChunks.forEach { chunk ->
        buildListener.onTaskOutput(myTaskId, chunk.output, ProcessOutputType.STDOUT)
        chunk.waitCondition?.let { condition ->
          waitForCondition(10, TimeUnit.SECONDS) { condition(deliveredEvents) }
        }
      }
      if (exception != null) {
        buildListener.onFailure(basePath, myTaskId, exception)
      } else {
        buildListener.onSuccess(basePath, myTaskId)
      }
      buildListener.onEnd(basePath, myTaskId)
      assertThat(finishBuildEventDelivered.await(10, TimeUnit.SECONDS)).isTrue()
    } finally {
      Disposer.dispose(listenerDisposable)
    }
  }

  private data class ExpectedBuildErrorMessage(
    val errorType: BuildErrorMessage.ErrorType,
    val fileType: BuildErrorMessage.FileType,
    val fileIncluded: Boolean,
    val lineIncluded: Boolean,
  )

  private fun List<BuildErrorMessage>.checkSentMetricsData(expected: List<ExpectedBuildErrorMessage>) {
    // GradleOutputMessageDispatcher parses task output and top-level FAILURE blocks on separate
    // reader coroutines, so BuildOutputErrorsListener may record error events in any order.
    assertThat(
        map {
          ExpectedBuildErrorMessage(
            errorType = it.errorShownType,
            fileType = it.fileIncludedType,
            fileIncluded = it.fileLocationIncluded,
            lineIncluded = it.lineLocationIncluded,
          )
        }
      )
      .containsExactlyElementsIn(expected)
  }

  private fun getMatchingNodesConsoleContent(nameFilter: Predicate<String>): String {
    val buildView = projectRule.project.getService(BuildViewManager::class.java).getBuildView(myTaskId)!!
    val eventView = buildView.getView(BuildTreeConsoleView::class.java.name, BuildTreeConsoleView::class.java)!!
    BuildViewAssertions.showAllNodes(eventView)
    BuildViewAssertions.assertBuildViewTreeText(buildView) { println("=== Tree Presentation\n$it\n===") }
    // Drain BuildTreeConsoleView's background invoker so all build events (including
    // FinishBuildEvent's fallback root-console selection) have settled before driving selection.
    eventView.invokeLater {}.blockingGet(10, TimeUnit.SECONDS)

    val rootConsole = checkNotNull(buildView.consoleView).unwrapDelegate()
    val tree = eventView.tree
    val (progressRootNode, nodes) =
      runInEdtAndGet {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        PlatformTestUtil.waitWhileBusy(tree)

        val root = tree.model.root as DefaultMutableTreeNode
        val progressRoot = root.firstChild as DefaultMutableTreeNode
        val matchingNodes =
          TreeUtil.treeNodeTraverser(root)
            .filter {
              val userObject = (it as DefaultMutableTreeNode).userObject
              nameFilter.test(userObject.toString())
            }
            .toList()
        progressRoot to matchingNodes
      }

    val result = mutableListOf<String>()

    nodes.forEach { node ->
      // With build.toolwindow.split enabled, JTree selection propagates asynchronously to the
      // console view via coroutines (BuildTreeView -> BuildTreeViewModel ->
      // BuildTreeConsoleView.selectNode), and auto-selection of the first error node can leave the
      // JTree selected before the console switches (or after FinishBuildEvent resets the console
      // view to the progress root node). Select the progress root node first as a barrier, then
      // select the target node and wait until its console becomes active.
      if (node != progressRootNode) {
        runInEdtAndGet {
          TreeUtil.selectNode(tree, progressRootNode)
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          PlatformTestUtil.waitWhileBusy(tree)
        }
        waitForCondition(10, TimeUnit.SECONDS) {
          runInEdtAndGet {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            eventView.selectedNodeConsole === rootConsole
          }
        }
      }

      val selectedPathComponent = runInEdtAndGet {
        TreeUtil.selectNode(tree, node)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        PlatformTestUtil.waitWhileBusy(tree)
        tree.selectionPath!!.lastPathComponent
      }
      if (node != selectedPathComponent) {
        assertEquals(node.toString(), selectedPathComponent.toString())
      }

      var selectedNodeConsole: ExecutionConsole? = null
      waitForCondition(10, TimeUnit.SECONDS) {
        val console = runInEdtAndGet {
          PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
          eventView.selectedNodeConsole
        }
        val ready = console != null && (node == progressRootNode || console !== rootConsole)
        if (ready) {
          selectedNodeConsole = console
        }
        ready
      }

      val buildTreeNode = (node as DefaultMutableTreeNode).userObject as BuildTreeNode
      val kind =
        when {
          buildTreeNode.visibleAlways -> "ERROR"
          buildTreeNode.visibleAsWarning -> "WARNING"
          else -> ""
        }

      val (selectedPathText, consoleText) =
        runInEdtAndGet {
          val pathText =
            tree.selectionPath!!.path.joinToString(prefix = "Path:", separator = " > ") {
              it.toString()
            }
          pathText to (selectedNodeConsole as? ConsoleViewImpl)?.text
        }

      result.add(
        buildString {
          appendLine(selectedPathText)
          appendLine(kind)
          appendLine(consoleText)
          append("---")
        }
      )
    }
    return result.joinToString(separator = "\n")
  }

  private fun File.readTestFile(fileName: String, replacements: List<Pair<String, String>> = emptyList()): String {
    val file = this.resolve(fileName)
    var output = FileUtil.loadFile(file)
    replacements.forEach { (from, to) -> output = output.replace(from, to) }
    return output
  }

  private fun runChecks(
    expectedTreeStructure: String,
    consoleContentCheckers: List<Pair<Predicate<String>, String>>,
    expectedBuildErrorMessages: List<ExpectedBuildErrorMessage>?,
  ) {
    // Check BuildOutputWindow messages
    buildViewTestFixture.assertBuildViewTreeEquals(expectedTreeStructure)

    consoleContentCheckers.forEach { (consoleFilter, expectedConsoleContent) ->
      val consolesDump = getMatchingNodesConsoleContent(consoleFilter)
      assertThat(consolesDump).isEqualTo(expectedConsoleContent)
    }

    val buildOutputWindowEvents = myTracker.usages.filter { it.studioEvent.hasBuildOutputWindowStats() }

    if (expectedBuildErrorMessages == null) {
      assertThat(buildOutputWindowEvents).isEmpty()
    } else {
      assertThat(buildOutputWindowEvents).hasSize(1)
      buildOutputWindowEvents
        .first()
        .studioEvent
        .buildOutputWindowStats
        .buildErrorMessagesList
        .checkSentMetricsData(expectedBuildErrorMessages)
    }
  }

  @Test
  fun testAndroidGradlePluginErrors() {
    AssumeUtil.assumeNotWindows() // TODO (b/399625141): fix on windows
    val path = File(basePath, "styles.xml")
    val absolutePath = path.absolutePath
    val testDir = File(FileUtil.toSystemDependentName(testDataPath)).resolve("androidGradlePluginErrors")
    val gradleOutput = testDir.readTestFile("gradleOutput.txt", listOf("\$absolutePath" to absolutePath))
    // TODO (b/372180686): extra `Android resource linking failed` message is currently generated
    val expectedTreeStructure = testDir.readTestFile("expectedTreeStructure.txt")
    val expectedConsoleContent =
      if (additionalQuickfixProviderAvailable == true) {
        testDir.readTestFile("expectedConsoleContent-withQuickfixProvider.txt", listOf("\$stylesXmlPath" to absolutePath))
      } else {
        testDir.readTestFile("expectedConsoleContent.txt", listOf("\$stylesXmlPath" to absolutePath))
      }

    replayGradleOutput(
      myTaskId = myTaskId,
      outputChunks = listOf(OutputChunk(gradleOutput)),
      exception = RuntimeException("fake exception for test"),
    )

    runChecks(
      expectedTreeStructure = expectedTreeStructure,
      consoleContentCheckers = listOf(Predicate<String> { it == "Android resource linking failed" } to expectedConsoleContent),
      expectedBuildErrorMessages =
        listOf(
          ExpectedBuildErrorMessage(AAPT, PROJECT_FILE, fileIncluded = true, lineIncluded = true),
          ExpectedBuildErrorMessage(AAPT, PROJECT_FILE, fileIncluded = true, lineIncluded = true),
          ExpectedBuildErrorMessage(AAPT, PROJECT_FILE, fileIncluded = true, lineIncluded = true),
          ExpectedBuildErrorMessage(AAPT, PROJECT_FILE, fileIncluded = true, lineIncluded = true),
          ExpectedBuildErrorMessage(UNKNOWN_ERROR_TYPE, UNKNOWN_FILE_TYPE, fileIncluded = false, lineIncluded = false),
        ),
    )
  }

  @Test
  fun testXmlParsingError() {
    val path = File(basePath, "AndroidManifest.xml").absolutePath
    val testDir = File(FileUtil.toSystemDependentName(testDataPath)).resolve("xmlParsingError")
    val gradleOutput = testDir.readTestFile("gradleOutput.txt", listOf("\$path" to path))
    val expectedTreeStructure = testDir.readTestFile("expectedTreeStructure.txt")
    val expectedConsoleContent =
      if (additionalQuickfixProviderAvailable == true) {
        testDir.readTestFile("expectedConsoleContent-withQuickfixProvider.txt", listOf("\$basePath" to basePath))
      } else {
        testDir.readTestFile("expectedConsoleContent.txt", listOf("\$basePath" to basePath))
      }

    replayGradleOutput(
      myTaskId = myTaskId,
      outputChunks = listOf(OutputChunk(gradleOutput)),
      exception = RuntimeException("fake exception for test"),
    )

    runChecks(
      expectedTreeStructure = expectedTreeStructure,
      consoleContentCheckers = listOf(Predicate<String> { it.startsWith("Attribute name ") } to expectedConsoleContent),
      expectedBuildErrorMessages =
        listOf(ExpectedBuildErrorMessage(XML_PARSER, UNKNOWN_FILE_TYPE, fileIncluded = false, lineIncluded = false)),
    )
  }

  @Test
  fun testSyncXmlParseErrors() {
    val testDir = File(FileUtil.toSystemDependentName(testDataPath)).resolve("xmlParsingErrorsDuringSync")
    val gradleOutput = testDir.readTestFile("gradleOutput.txt")
    val expectedTreeStructure = testDir.readTestFile("expectedTreeStructure.txt")
    val expectedConsoleContent =
      if (additionalQuickfixProviderAvailable == true) {
        testDir.readTestFile("expectedConsoleContent-withQuickfixProvider.txt", listOf("\$basePath" to basePath))
      } else {
        testDir.readTestFile("expectedConsoleContent.txt", listOf("\$basePath" to basePath))
      }

    replayGradleOutput(myTaskId = myTaskId, outputChunks = listOf(OutputChunk(gradleOutput)), exception = null)

    runChecks(
      expectedTreeStructure = expectedTreeStructure,
      consoleContentCheckers = listOf(Predicate<String> { it.startsWith("cvc-complex-type.2.4.") } to expectedConsoleContent),
      expectedBuildErrorMessages = null, // We don't report anything if it is not a failure
    )
  }

  @Test
  fun testInterleavedClangAndNonNativeTaskOutput() {
    val cppPath = File(basePath, "native-lib.cpp").absolutePath
    val cxxAbiDir = File(basePath, ".cxx/Debug/4c2h4t3a/arm64-v8a").absolutePath

    val chunk1 =
      """
      Executing tasks: [:app:assembleDebug]
      > Task :app:preBuild UP-TO-DATE
      > Task :app:buildCMakeDebug[arm64-v8a]
      C/C++: ninja: Entering directory `$cxxAbiDir'
      C/C++: $cppPath:5:9: warning: unused variable 'unusedVar' [-Wunused-variable]
      C/C++: 1 warning generated.
      > Task :app:compileDebugJavaWithJavac
      warning: [options] bootstrap class path not set in conjunction with -source 8
      """
        .trimIndent() + "\n"

    val chunk2 =
      """
      > Task :app:buildCMakeDebug[arm64-v8a] FAILED
      C/C++: $cppPath:10:5: error: use of undeclared identifier 'undeclaredVar'

      FAILURE: Build failed with an exception.

      * What went wrong:
      Execution failed for task ':app:buildCMakeDebug[arm64-v8a]'.
      > Compilation failed; see the compiler error output for details.

      * Try:
      > Run with --stacktrace option to get the stack trace.

      BUILD FAILED in 2s
      """
        .trimIndent() + "\n"

    replayGradleOutput(
      myTaskId = myTaskId,
      outputChunks =
        listOf(
          OutputChunk(
            chunk1,
            waitCondition = { events ->
              val messages = events.filterIsInstance<MessageEvent>().map { it.message }
              messages.any { it.startsWith("unused variable 'unusedVar'") } &&
                messages.any { it.startsWith("[options] bootstrap class path") }
            },
          ),
          OutputChunk(chunk2),
        ),
      exception = RuntimeException("fake exception for test"),
    )

    val expectedTreeStructure =
      """
      -
       -failed
        :app:preBuild
        -:app:buildCMakeDebug[arm64-v8a]
         -native-lib.cpp
          unused variable 'unusedVar' [-Wunused-variable] [arm64-v8a]
          use of undeclared identifier 'undeclaredVar' [arm64-v8a]
        -:app:compileDebugJavaWithJavac
         [options] bootstrap class path not set in conjunction with -source 8
        fake exception for test
      """
        .trimIndent()

    val quickFixSuffix = if (additionalQuickfixProviderAvailable == true) "\nAdditional quickfix link\n" else ""
    val expectedClangErrorConsole =
      "Path: > failed > :app:buildCMakeDebug[arm64-v8a] > native-lib.cpp > use of undeclared identifier 'undeclaredVar' [arm64-v8a]\n" +
        "ERROR\n" +
        "$cppPath:10:5: error: use of undeclared identifier 'undeclaredVar'" +
        quickFixSuffix +
        "\n---"
    val expectedJavaWarningConsole =
      "Path: > failed > :app:compileDebugJavaWithJavac > [options] bootstrap class path not set in conjunction with -source 8\n" +
        "WARNING\n" +
        "[options] bootstrap class path not set in conjunction with -source 8" +
        (if (additionalQuickfixProviderAvailable == true) "\nAdditional quickfix link\n" else "\n") +
        "\n---"

    runChecks(
      expectedTreeStructure = expectedTreeStructure,
      consoleContentCheckers =
        listOf(
          Predicate<String> { it.startsWith("use of undeclared identifier") } to expectedClangErrorConsole,
          Predicate<String> { it.startsWith("[options] bootstrap class path") } to expectedJavaWarningConsole,
        ),
      expectedBuildErrorMessages = listOf(ExpectedBuildErrorMessage(CLANG, PROJECT_FILE, fileIncluded = true, lineIncluded = true)),
    )
  }
}
