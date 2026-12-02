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
package com.android.tools.idea.editors.strings

import com.android.ide.common.resources.Locale
import com.android.testutils.waitForCondition
import com.android.tools.idea.editors.strings.model.StringResourceRepository
import com.android.tools.idea.editors.strings.table.StringResourceTable
import com.android.tools.idea.editors.strings.table.StringResourceTableModel
import com.android.tools.idea.res.ModuleResourceRepository
import com.android.tools.idea.res.ResourceFolderRegistry
import com.android.tools.idea.res.StringResourceWriter
import com.android.tools.perflogger.Analyzer
import com.android.tools.perflogger.Benchmark
import com.android.tools.perflogger.Metric
import com.android.tools.perflogger.Metric.MetricSample
import com.android.tools.perflogger.WindowDeviationAnalyzer
import com.intellij.ide.DataManager
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.concurrency.EdtExecutorService
import java.awt.datatransfer.StringSelection
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.jetbrains.android.AndroidTestCase

private const val STRING_COUNT = 3000
private const val WARM_UP_COUNT = 3
private const val SAMPLE_COUNT = 10

/**
 * How long loading the strings, and a paste or delete until the table shows the new values, may take before the test fails. They take well
 * under a second, so a regression far beyond the tolerance of the analyzer fails the test. Even if every round took almost this long for
 * both, the 3 tests of 13 rounds would take 13 minutes, plus the setup of the tests and the files, well within the "eternal" (one hour)
 * timeout of the perfgate target in BUILD.
 */
private val TIMEOUT = 10.seconds

private val BENCHMARK =
  Benchmark.Builder("DesignTools Translations Editor Benchmark")
    .setProject("Design Tools")
    .setDescription(
      "Time to paste or delete $STRING_COUNT strings in one locale column of the Translations Editor ($SAMPLE_COUNT samples)."
    )
    .build()

/**
 * Flags a regression when the median of a run exceeds the median of the recent runs by more than the default tolerance (5% of the median
 * plus one median absolute deviation).
 */
private val ANALYZER =
  WindowDeviationAnalyzer.Builder()
    .setMetricAggregate(Analyzer.MetricAggregate.MEDIAN)
    .setRunInfoQueryLimit(50)
    .addMedianTolerance(WindowDeviationAnalyzer.MedianToleranceParams.Builder().build())
    .build()

/**
 * Benchmarks pasting and deleting many strings in one locale column of the Translations Editor.
 *
 * Each sample uses a new resource directory with [STRING_COUNT] strings, and records two metrics: the time the UI is frozen, which is the
 * time the EDT is busy (the paste or delete itself, plus the EDT events it causes until the table shows all the new values, such as the
 * reload of the pasted cells), and the time until the table shows all the new values (which also includes the repository update in the
 * background). The first rounds warm up the JVM and aren't recorded. Only the paste or delete itself is measured, not the preparation
 * (filling the clipboard or selecting the rows).
 */
class PerfgateTranslationsEditorTest : AndroidTestCase() {
  private enum class Operation {
    /** Pastes translations for strings that have none. */
    ADD,
    /** Pastes translations over existing ones. */
    UPDATE,
    /** Deletes existing translations with Delete Strings. */
    DELETE,
  }

  override fun setUp() {
    super.setUp()
    HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
    // Skips a comparison of the whole PSI and document text after every PSI change, which only runs in unit test mode, so the times are
    // closer to the times in production.
    ApplicationManagerEx.setInStressTest(true)
  }

  override fun tearDown() {
    try {
      ApplicationManagerEx.setInStressTest(false)
    } finally {
      super.tearDown()
    }
  }

  fun testPasteNewTranslations() {
    benchmark(Operation.ADD, "translations_editor_paste_new")
  }

  fun testPasteUpdatedTranslations() {
    benchmark(Operation.UPDATE, "translations_editor_paste_update")
  }

  fun testDeleteTranslations() {
    benchmark(Operation.DELETE, "translations_editor_delete")
  }

  private fun benchmark(operation: Operation, metricName: String) {
    val uiFrozenSamples = mutableListOf<MetricSample>()
    val totalSamples = mutableListOf<MetricSample>()
    for (sample in -WARM_UP_COUNT until SAMPLE_COUNT) {
      val warmUp = sample < 0
      // Disposes the panel and the repository of each sample, so later samples don't run with more garbage collection pressure.
      val sampleDisposable = Disposer.newDisposable(testRootDisposable, "Translations Editor benchmark sample $sample")
      try {
        val panel = createPanel(if (warmUp) "res_warm_up${-sample}" else "res$sample", operation != Operation.ADD, sampleDisposable)
        val table = panel.table
        val model = table.model
        val frColumn = findLocaleColumn(model, "fr")
        val expectedValue = if (operation == Operation.DELETE) "" else "New ${STRING_COUNT - 1}"
        val action = if (operation == Operation.DELETE) prepareDelete(panel, frColumn) else preparePaste(table, frColumn)
        // Runs the EDT events left from the preparation, so that only the events the action causes are measured:
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        // The times since the start when the table showed the new value of the last cell, and when the repository processed the changes.
        // Recorded when they happen, not when waitFor notices, which polls.
        var start = TimeSource.Monotonic.markNow()
        var tableUpdated: Duration? = null
        var repositoryUpdated: Duration? = null
        val lastRow = STRING_COUNT - 1
        model.addTableModelListener { event ->
          if (tableUpdated == null && lastRow in event.firstRow..event.lastRow && expectedValue == model.getValueAt(lastRow, frColumn)) {
            tableUpdated = start.elapsedNow()
          }
        }
        start = TimeSource.Monotonic.markNow()
        action()
        val actionTime = start.elapsedNow()
        if (actionTime > TIMEOUT) fail("$operation of sample $sample took $actionTime, more than $TIMEOUT")
        // Started after the action, so events that the action dispatches itself aren't counted twice:
        val edtEventTimer = EdtEventTimer(sampleDisposable)
        model.data!!.repository.invokeAfterPendingUpdatesFinish(model.getKey(lastRow)) { repositoryUpdated = start.elapsedNow() }
        waitFor("the table to show the new values of sample $sample", TIMEOUT - actionTime) {
          tableUpdated != null && repositoryUpdated != null
        }
        val total = maxOf(tableUpdated!!, repositoryUpdated!!)
        val uiFrozen = actionTime + edtEventTimer.dispatchNanos.nanoseconds
        if (sample == -WARM_UP_COUNT) {
          checkValues(model, frColumn, operation)
          // The reload of the pasted cells runs as a later EDT event, so the timer must have measured it. Otherwise ui_frozen would
          // silently leave out the EDT events, e.g. if the platform stopped running the event processors for them:
          if (operation != Operation.DELETE) assertTrue("No EDT events were measured", edtEventTimer.dispatchNanos > 0)
        }

        if (!warmUp) {
          uiFrozenSamples.add(MetricSample(System.currentTimeMillis(), uiFrozen.inWholeMilliseconds))
          totalSamples.add(MetricSample(System.currentTimeMillis(), total.inWholeMilliseconds))
        }
      } finally {
        Disposer.dispose(sampleDisposable)
      }
    }
    commit("${metricName}_ui_frozen", uiFrozenSamples)
    commit("${metricName}_total", totalSamples)
  }

  /**
   * Creates a panel with [STRING_COUNT] strings in [directoryName], with French translations if [translated]. The panel and its repository
   * are disposed with [parentDisposable].
   */
  private fun createPanel(directoryName: String, translated: Boolean, parentDisposable: Disposable): StringResourceViewPanel {
    val defaults = StringBuilder("<resources>\n")
    val translations = StringBuilder("<resources>\n")
    // An existing French translation makes "fr" a column of the table:
    translations.append("    <string name=\"zz_fr_only\">Seulement en français</string>\n")
    for (i in 0 until STRING_COUNT) {
      defaults.append("    <string name=\"key$i\">Default $i</string>\n")
      if (translated) {
        translations.append("    <string name=\"key$i\">Old $i</string>\n")
      }
    }
    myFixture.addFileToProject("$directoryName/values/strings.xml", defaults.append("</resources>\n").toString())
    myFixture.addFileToProject("$directoryName/values-fr/strings.xml", translations.append("</resources>\n").toString())
    val resourceDirectory = myFixture.findFileInTempDir(directoryName)
    val repository = ModuleResourceRepository.createForTest(myFacet, listOf(resourceDirectory))
    // The repository is registered with the facet, which lives until the end of the test, so dispose it with the sample. Its folder
    // repository stays cached in ResourceFolderRegistry until memory runs low, so evict it with the sample too. This evicts all folder
    // repositories of the facet, which is safe because the test only uses the repositories it creates itself:
    Disposer.register(parentDisposable) {
      Disposer.dispose(repository)
      ResourceFolderRegistry.getInstance(project).reset(myFacet)
    }
    val stringRepository = StringResourceRepository.create(repository, project)
    // Like Utils.createStringRepository, but with more time to load the strings on a busy perfgate machine:
    val loaded = AtomicBoolean()
    repository.invokeAfterPendingUpdatesFinish(EdtExecutorService.getInstance()) { loaded.set(true) }
    waitFor("the strings in $directoryName to load", TIMEOUT) { loaded.get() }

    val panel = StringResourceViewPanel(myFacet, parentDisposable) { StringResourceWriter.INSTANCE }
    val table = panel.table
    table.model = StringResourceTableModel(stringRepository, project)
    // Like ResourceLoadingTask, so the panel updates as in production:
    panel.addUpdateListenerToNewStringResourceModel()
    panel.stopLoading()
    assertEquals("key0", table.getValueAt(0, StringResourceTableModel.KEY_COLUMN))
    return panel
  }

  /**
   * Prepares pasting a new value into the cells of [column] for the [STRING_COUNT] strings, which are the first rows, and returns the paste
   * to measure.
   */
  private fun preparePaste(table: StringResourceTable, column: Int): () -> Unit {
    val clipboard = StringBuilder()
    for (i in 0 until STRING_COUNT) {
      clipboard.append("New ").append(i).append('\n')
    }
    CopyPasteManager.getInstance().setContents(StringSelection(clipboard.toString()))
    selectCell(table, 0, column)
    val pasteProvider = PlatformDataKeys.PASTE_PROVIDER.getData(DataManager.getInstance().getDataContext(table.frozenTable))
    assertNotNull(pasteProvider)
    return { pasteProvider!!.performPaste(DataContext.EMPTY_CONTEXT) }
  }

  /**
   * Prepares deleting the values in the cells of [column] for the [STRING_COUNT] strings, which are the first rows, and returns the delete
   * to measure.
   */
  private fun prepareDelete(panel: StringResourceViewPanel, column: Int): () -> Unit {
    val table = panel.table
    selectCell(table, 0, column)
    table.scrollableTable.changeSelection(STRING_COUNT - 1, table.scrollableTable.selectedColumn, false, true)
    assertEquals(STRING_COUNT, table.selectedModelRows.size)
    return panel::deleteStrings
  }

  /**
   * Selects the cell at [viewRow] and [modelColumn]. [StringResourceTable.selectCellAt] takes a view column, which differs from the model
   * column if columns are hidden or reordered, so this looks for the view column that the table maps to the model column.
   */
  private fun selectCell(table: StringResourceTable, viewRow: Int, modelColumn: Int) {
    for (viewColumn in 0 until table.columnCount) {
      table.selectCellAt(viewRow, viewColumn)
      if (table.selectedModelColumnIndex == modelColumn) return
    }
    throw AssertionError("Column not shown: $modelColumn")
  }

  /** Waits for [condition] while dispatching EDT events, and fails with [description] after [timeout]. */
  private fun waitFor(description: String, timeout: Duration, condition: () -> Boolean) {
    try {
      waitForCondition(timeout.coerceAtLeast(Duration.ZERO), condition)
    } catch (e: TimeoutException) {
      throw TimeoutException("Timed out after $timeout waiting for $description").initCause(e)
    }
  }

  /**
   * Checks that the [operation] changed all [STRING_COUNT] cells of [column], and nothing else in it, so the benchmark measures the whole
   * operation. Outside of the measured time.
   */
  private fun checkValues(model: StringResourceTableModel, column: Int, operation: Operation) {
    for (row in 0 until STRING_COUNT) {
      assertEquals("Row $row", if (operation == Operation.DELETE) "" else "New $row", model.getValueAt(row, column))
    }
    val frOnlyRow = (0 until model.rowCount).single { model.getKey(it).name == "zz_fr_only" }
    assertEquals("Seulement en français", model.getValueAt(frOnlyRow, column))
  }

  /**
   * Measures the time the EDT spends dispatching events, such as the reload of the pasted cells, which runs after the write command of a
   * paste and freezes the UI too. Nested events are counted once, as part of the event that dispatches them.
   */
  private class EdtEventTimer(parentDisposable: Disposable) {
    private var depth = 0
    private var eventStart = 0L
    var dispatchNanos = 0L
      private set

    init {
      val queue = IdeEventQueue.getInstance()
      queue.addPreprocessor(
        {
          if (depth++ == 0) {
            eventStart = System.nanoTime()
          }
          false
        },
        parentDisposable,
      )
      queue.addPostprocessor(
        {
          // Skips the end of an event that started before the timer, such as the one running the test.
          if (depth > 0 && --depth == 0) {
            dispatchNanos += System.nanoTime() - eventStart
          }
          false
        },
        parentDisposable,
      )
    }
  }

  private fun findLocaleColumn(model: StringResourceTableModel, language: String): Int {
    for (column in StringResourceTableModel.FIXED_COLUMN_COUNT until model.columnCount) {
      if (Locale.create(language) == model.getLocale(column)) return column
    }
    throw AssertionError("Locale column not found: $language")
  }

  private fun commit(metricName: String, samples: List<MetricSample>) {
    val metric = Metric(metricName)
    metric.setAnalyzers(BENCHMARK, setOf(ANALYZER))
    metric.addSamples(BENCHMARK, *samples.toTypedArray())
    metric.commit()
  }
}
