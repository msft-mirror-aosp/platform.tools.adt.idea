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
package com.android.tools.idea.testartifacts.instrumented

import com.android.ddmlib.testrunner.TestIdentifier
import com.google.common.truth.Truth.assertThat
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

/** Matches the elapsed time in a service message, which varies between runs. */
private val DURATION_ATTRIBUTE = Regex("duration='\\d+'")

/** Unit tests for [AndroidTestListener]. */
@RunWith(JUnit4::class)
class AndroidTestListenerTest {

  private val console = mock<ConsoleView>()
  private val listener = AndroidTestListener(console)

  private val fooTestA = TestIdentifier("com.example.FooTest", "testA")
  private val fooTestB = TestIdentifier("com.example.FooTest", "testB")
  private val barTestC = TestIdentifier("com.example.BarTest", "testC")

  @Test
  fun testRunStartedPrintsBannerAndEnteredTheMatrixMessage() {
    listener.testRunStarted("runName", /* testCount= */ 3)

    assertThat(printedLines()).containsExactly("Started running tests\n", "##teamcity[enteredTheMatrix]\n").inOrder()
  }

  @Test
  fun firstTestOfClassStartsSuiteBeforeTest() {
    listener.testStarted(fooTestA)

    assertThat(printedLines())
      .containsExactly(
        "##teamcity[testSuiteStarted name='com.example.FooTest' locationHint='android://com.example.FooTest']\n",
        "##teamcity[testStarted name='testA' locationHint='android://com.example.FooTest.testA()']\n",
      )
      .inOrder()
  }

  @Test
  fun testsOfSameClassShareOneSuiteThatTestRunEndedFinishes() {
    listener.testStarted(fooTestA)
    listener.testEnded(fooTestA, emptyMap())
    listener.testStarted(fooTestB)
    listener.testEnded(fooTestB, emptyMap())
    listener.testRunEnded(/* elapsedTime= */ 0, emptyMap())

    assertThat(printedLines())
      .containsExactly(
        "##teamcity[testSuiteStarted name='com.example.FooTest' locationHint='android://com.example.FooTest']\n",
        "##teamcity[testStarted name='testA' locationHint='android://com.example.FooTest.testA()']\n",
        "##teamcity[testFinished name='testA' duration='<ms>']\n",
        "##teamcity[testStarted name='testB' locationHint='android://com.example.FooTest.testB()']\n",
        "##teamcity[testFinished name='testB' duration='<ms>']\n",
        "##teamcity[testSuiteFinished name='com.example.FooTest' duration='<ms>']\n",
        "Tests ran to completion.\n",
      )
      .inOrder()
  }

  @Test
  fun testOfNewClassFinishesPreviousSuiteFirst() {
    listener.testStarted(fooTestA)
    listener.testEnded(fooTestA, emptyMap())
    clearInvocations(console)

    listener.testStarted(barTestC)

    assertThat(printedLines())
      .containsExactly(
        "##teamcity[testSuiteFinished name='com.example.FooTest' duration='<ms>']\n",
        "##teamcity[testSuiteStarted name='com.example.BarTest' locationHint='android://com.example.BarTest']\n",
        "##teamcity[testStarted name='testC' locationHint='android://com.example.BarTest.testC()']\n",
      )
      .inOrder()
  }

  @Test
  fun testRunEndedWithoutOpenSuiteOnlyPrintsCompletion() {
    listener.testRunEnded(/* elapsedTime= */ 0, emptyMap())

    assertThat(printedLines()).containsExactly("Tests ran to completion.\n")
  }

  @Test
  fun testEndedPrintsOnlyDisplayMetricsBeforeTestFinished() {
    listener.testStarted(fooTestA)
    clearInvocations(console)

    listener.testEnded(
      fooTestA,
      mapOf("android.studio.display.Peak memory" to "12 MB", "android.studio.other.metric" to "hidden"),
    )

    assertThat(printedLines()).containsExactly("Peak memory: 12 MB\n", "##teamcity[testFinished name='testA' duration='<ms>']\n").inOrder()
  }

  @Test
  fun testFailedReportsStackTraceAsError() {
    listener.testFailed(fooTestA, "java.lang.AssertionError: boom")

    assertThat(printedLines())
      .containsExactly("##teamcity[testFailed name='testA' message='' details='java.lang.AssertionError: boom' error='true']\n")
  }

  @Test
  fun testAssumptionFailureReportsTestIgnoredWithTrace() {
    listener.testAssumptionFailure(fooTestA, "AssumptionViolatedException: no network")

    assertThat(printedLines())
      .containsExactly(
        "##teamcity[testIgnored name='testA' message='Test ignored. Assumption Failed:' details='AssumptionViolatedException: no network']\n"
      )
  }

  @Test
  fun testIgnoredReportsTestIgnored() {
    listener.testIgnored(fooTestA)

    assertThat(printedLines()).containsExactly("##teamcity[testIgnored name='testA']\n")
  }

  @Test
  fun testRunFailedPrintsReasonAsError() {
    listener.testRunFailed("Process crashed.")

    assertThat(printedLines(ConsoleViewContentType.ERROR_OUTPUT)).containsExactly("Test running failed: Process crashed.\n")
    assertThat(printedLines()).isEmpty()
  }

  @Test
  fun testRunStoppedPrintsMessageAsError() {
    listener.testRunStopped(/* elapsedTime= */ 0)

    assertThat(printedLines(ConsoleViewContentType.ERROR_OUTPUT)).containsExactly("Test run stopped.\n\n")
    assertThat(printedLines()).isEmpty()
  }

  /** Returns the text printed to [console] as [type], in order, with durations masked. */
  private fun printedLines(type: ConsoleViewContentType = ConsoleViewContentType.NORMAL_OUTPUT): List<String> {
    val text = argumentCaptor<String>()
    verify(console, atLeast(0)).print(text.capture(), eq(type))
    return text.allValues.map { it.replace(DURATION_ATTRIBUTE, "duration='<ms>'") }
  }
}
