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
package com.android.tools.idea.debug

import com.intellij.debugger.BytecodeInspector
import com.intellij.debugger.actions.JvmSmartStepIntoErrorReporter
import com.intellij.debugger.actions.JvmSmartStepIntoHandler.SmartStepIntoDetectionStatus
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.PositionManagerAsync
import com.intellij.debugger.impl.DebuggerUtilsEx
import com.intellij.debugger.statistics.DebuggerStatistics
import com.intellij.debugger.statistics.Engine
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.util.parentOfType
import com.sun.jdi.LocalVariable
import com.sun.jdi.Location
import com.sun.jdi.Method
import com.sun.jdi.VirtualMachine
import java.util.LinkedList
import kexter.Dex
import kexter.DexBytecode
import kexter.DexMethod
import kexter.DexMethodDebugInfo
import kexter.Instruction
import kexter.InvokeInstruction
import kexter.LineTableEntry
import kexter.Opcode
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.kotlin.idea.debugger.base.util.safeAllLineLocations
import org.jetbrains.kotlin.idea.debugger.base.util.safeGetSourcePositionAsync
import org.jetbrains.kotlin.idea.debugger.base.util.safeMethod
import org.jetbrains.kotlin.idea.debugger.core.DexBytecodeInspector
import org.jetbrains.kotlin.idea.debugger.core.getInlineFunctionAndArgumentVariablesToBordersMap
import org.jetbrains.kotlin.idea.debugger.core.isInlineFunctionMarkerVariableName
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.KotlinMethodSmartStepTarget
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.KotlinSmartStepTargetFilterer
import org.jetbrains.kotlin.idea.debugger.stepping.smartStepInto.SmartStepIntoContext
import org.jetbrains.kotlin.psi.KtNamedFunction

class DexBytecodeInspectorImpl : DexBytecodeInspector, BytecodeInspector {
  /**
   * Checks if the method is a simple delegate to a static method by performing a bytecode instruction test.
   *
   * A simple delegate to a static method can be defined by these sets of opcodes:
   * ```
   * invoke-static
   * return
   * ```
   *
   * or
   *
   * ```
   * invoke-static
   * move-result
   * return
   * ```
   *
   * # Context
   * In Kotlin when providing a default implementation of a method in an interface:
   * ```
   * interface I {
   *     fun foo() {
   *     }
   * }
   * ```
   *
   * Two classes will be generated:
   * - `I.class`
   * - `I$DefaultImpls.class`
   *
   * The `I$DefaultImpls.class` will contain a static `foo` method with the default implementation.
   *
   * When implementing the `I` interface:
   * ```
   * class X : I
   * ```
   *
   * The `foo` method in `X` will simply call the `foo` method of `I$DefaultImpls`:
   * ```java
   *  public void foo();
   *    0: aload_0
   *    1: invokestatic  #18 // Method I$DefaultImpls.foo:(LI;)V
   *    4: return
   * ```
   */
  override fun hasOnlyInvokeStatic(method: Method): Boolean {
    val instructions = DexBytecode.fromBytes(method.bytecodes()).instructions
    if (instructions.isEmpty() || instructions.size > 3) {
      return false
    }

    return instructions.first().opcode.isInvokeStatic() &&
      instructions.last().opcode.isReturn() &&
      (instructions.size == 2 || instructions[1].opcode.isMoveResult())
  }

  @Suppress("UnstableApiUsage")
  override suspend fun filterAlreadyExecutedTargets(
    targets: List<KotlinMethodSmartStepTarget>,
    context: SmartStepIntoContext,
  ): List<KotlinMethodSmartStepTarget> {
    val (expression, debugProcess, position, lines, location) = context
    val visitation =
      location.safeMethod()?.let { method ->
        DexFinder.findDex(debugProcess, expression, location)?.let { dex ->
          visitMethod(targets, debugProcess, method, lines, location, dex)
        }
      }
    if (visitation == null) {
      DebuggerStatistics.logSmartStepIntoTargetsDetection(
        debugProcess.project,
        Engine.KOTLIN,
        SmartStepIntoDetectionStatus.BYTECODE_NOT_AVAILABLE,
      )
      return targets
    }
    val (eliminatedEqualsCalls, remainingEliminated) = visitation.eliminated.partition { it.methodInfo.isEqualsNullCall }
    if (remainingEliminated.isNotEmpty()) {
      if (Registry.`is`("debugger.kotlin.report.smart.step.into.targets.detection.failure")) {
        val targetStrings = remainingEliminated.map { "Target(name=${it.methodInfo.name}, info=${it.methodInfo})" }
        JvmSmartStepIntoErrorReporter.report(expression, debugProcess.session, position, "Failed to locate target calls: $targetStrings")
      }
      DebuggerStatistics.logSmartStepIntoTargetsDetection(
        debugProcess.project,
        Engine.KOTLIN,
        SmartStepIntoDetectionStatus.TARGETS_MISMATCH,
      )
      // We failed to filter out all smart step targets during the traversal of the whole method, so
      // we can't guarantee the correctness of filtering.
      return targets
    }
    DebuggerStatistics.logSmartStepIntoTargetsDetection(debugProcess.project, Engine.KOTLIN, SmartStepIntoDetectionStatus.SUCCESS)
    return when (eliminatedEqualsCalls.isNotEmpty()) {
      true -> visitation.unvisited - eliminatedEqualsCalls.toSet()
      false -> visitation.unvisited
    }
  }

  override fun isApplicable(virtualMachine: VirtualMachine) = DebuggerUtils.isAndroidVM(virtualMachine)

  override fun findInlineConditionalReturnLocations(method: Method, lineNumber: Int): List<Location> {
    val bytecode = DexBytecode.fromBytes(method.bytecodes(), method.getDebugInfo())
    val instructions = bytecode.instructionsForLineNumber(lineNumber)
    // // Implicit return instruction at the end of bytecode should not be treated as conditional return.
    val lastInstruction = bytecode.getLastInstructionOfLastLine()?.index ?: return emptyList()
    val returns = instructions.filter { it.opcode.isReturn() && it.index != lastInstruction }
    return returns.map { method.locationOfCodeIndex(it.index.toLong()) }
  }

  override fun isConditionalReturnLocation(location: Location): Boolean {
    val method = DebuggerUtilsEx.getMethod(location) ?: return false
    val bytecode = DexBytecode.fromBytes(method.bytecodes(), method.getDebugInfo())
    val instructions = bytecode.instructionsForLineNumber(location.lineNumber())
    val index = location.codeIndex().toUInt()
    val instruction = instructions.find { it.index == index } ?: return false

    // // Implicit return instruction at the end of bytecode should not be treated as conditional return.
    return instruction.opcode.isReturn() && instruction.index != bytecode.getLastInstructionOfLastLine()?.index
  }

  // TODO(b/594208784): Add override and remove @Suppress("unused") once IDEA-396856 is merged.
  @Suppress("unused")
  fun removeSameLineLocations(method: Method, locations: List<Location>): List<Location> {
    if (locations.size < 2) {
      return locations
    }
    val bytecodes = method.bytecodes()
    val bytecode = DexBytecode.fromBytes(bytecodes)
    if (bytecode.instructions.isEmpty()) {
      return locations
    }
    val sorted = locations.sortedBy { it.codeIndex() }
    val lastInsnIndex = bytecode.instructions.last().index.toLong()
    if (sorted.first().codeIndex() < 0 || sorted.last().codeIndex() > lastInsnIndex) {
      return locations
    }
    val branchTargets = collectBranchTargets(bytecode.instructions, bytecodes)
    val result = mutableListOf<Location>()
    var locIdx = 0
    var newBlock = true
    for (instruction in bytecode.instructions) {
      val insnIndex = instruction.index.toLong()
      if (insnIndex in branchTargets || instruction.opcode == Opcode.MOVE_EXCEPTION) {
        newBlock = true
      }
      while (locIdx < sorted.size && sorted[locIdx].codeIndex() <= insnIndex) {
        if (newBlock) {
          result.add(sorted[locIdx])
          newBlock = false
        }
        locIdx++
      }
      if (locIdx >= sorted.size) break
      if (instruction.opcode.endsBasicBlock()) {
        newBlock = true
      }
    }
    return result
  }

  companion object {
    /**
     * Returns the contiguous slice of [instructions] containing [targetCodeIndex] that belongs to a single execution of [lines], bounded by
     * unconditional method exits (`return*`, `throw`), exception handler entries (`move-exception`), and non-inline instructions on other
     * lines.
     *
     * This prevents duplicated copies of [lines] (such as a `finally` block emitted before `catch` by D8) from marking targets as already
     * visited before [targetCodeIndex] is reached.
     */
    @VisibleForTesting
    internal fun findTargetSegment(
      instructions: List<Instruction>,
      lineTable: List<LineTableEntry>,
      inlineRanges: List<LongRange>,
      lines: ClosedRange<Int>,
      targetCodeIndex: UInt,
    ): List<Instruction>? {
      var lineTableIdx = 0
      var currentLineNumber: Int? = null
      var segmentStart: Int? = null
      var targetSeen = false

      for ((i, insn) in instructions.withIndex()) {
        while (lineTableIdx < lineTable.size && lineTable[lineTableIdx].index <= insn.index) {
          currentLineNumber = lineTable[lineTableIdx].lineNumber
          lineTableIdx++
        }

        val inInline = segmentStart != null && inlineRanges.any { insn.index.toLong() in it }

        if (!inInline && insn.opcode == Opcode.MOVE_EXCEPTION) {
          if (targetSeen && segmentStart != null) {
            return instructions.subList(segmentStart, i)
          }
          segmentStart = null
        }

        val inLines = currentLineNumber != null && (currentLineNumber - 1) in lines

        if (!inLines && !inInline) {
          if (targetSeen && segmentStart != null) {
            return instructions.subList(segmentStart, i)
          }
          segmentStart = null
          continue
        }

        if (segmentStart == null) {
          segmentStart = i
        }
        if (insn.index == targetCodeIndex) {
          targetSeen = true
        }

        if (!inInline && (insn.opcode.isReturn() || insn.opcode == Opcode.THROW)) {
          if (targetSeen) {
            return instructions.subList(segmentStart, i + 1)
          }
          segmentStart = null
        }
      }

      return when (targetSeen && segmentStart != null) {
        true -> instructions.subList(segmentStart, instructions.size)
        false -> null
      }
    }
  }
}

private fun collectBranchTargets(instructions: List<Instruction>, bytecodes: ByteArray): Set<Long> {
  val targets = HashSet<Long>()
  for (insn in instructions) {
    val base = insn.index.toLong()
    val p = insn.payload
    when (insn.opcode) {
      Opcode.GOTO -> targets.add(base + p[0].toLong())
      Opcode.GOTO_16 -> targets.add(base + readShortLe(p, 1).toLong())
      Opcode.GOTO_32 -> targets.add(base + readIntLe(p, 1).toLong())
      in Opcode.IF_EQ..Opcode.IF_LEZ -> targets.add(base + readShortLe(p, 1).toLong())
      Opcode.PACKED_SWITCH -> addSwitchTargets(base, readIntLe(p, 1), bytecodes, isPacked = true, targets)
      Opcode.SPARSE_SWITCH -> addSwitchTargets(base, readIntLe(p, 1), bytecodes, isPacked = false, targets)
      else -> Unit
    }
  }
  return targets
}

private fun addSwitchTargets(base: Long, tableOffset: Int, bytecodes: ByteArray, isPacked: Boolean, targets: MutableSet<Long>) {
  val tableByteOffsetLong = (base + tableOffset) * 2
  if (tableByteOffsetLong < 0 || tableByteOffsetLong + 4 > bytecodes.size) return
  val tableByteOffset = tableByteOffsetLong.toInt()
  val ident = readShortLe(bytecodes, tableByteOffset).toInt() and 0xFFFF
  val expectedIdent =
    when (isPacked) {
      true -> 0x0100
      false -> 0x0200
    }
  if (ident != expectedIdent) return
  val size = readShortLe(bytecodes, tableByteOffset + 2).toInt() and 0xFFFF
  val targetsStartLong =
    when (isPacked) {
      true -> tableByteOffsetLong + 8 // ident(2) + size(2) + first_key(4)
      false -> tableByteOffsetLong + 4 + size.toLong() * 4 // ident(2) + size(2) + keys(size * 4)
    }
  if (targetsStartLong + size.toLong() * 4 > bytecodes.size) return
  val targetsStart = targetsStartLong.toInt()
  for (i in 0 until size) {
    targets.add(base + readIntLe(bytecodes, targetsStart + i * 4).toLong())
  }
}

private fun readShortLe(bytes: ByteArray, offset: Int): Short =
  ((bytes[offset].toInt() and 0xFF) or (bytes[offset + 1].toInt() shl 8)).toShort()

private fun readIntLe(bytes: ByteArray, offset: Int): Int =
  (bytes[offset].toInt() and 0xFF) or
    ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
    ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
    (bytes[offset + 3].toInt() shl 24)

private fun Opcode.endsBasicBlock(): Boolean =
  isReturn() ||
    this == Opcode.THROW ||
    this == Opcode.GOTO ||
    this == Opcode.GOTO_16 ||
    this == Opcode.GOTO_32 ||
    this == Opcode.PACKED_SWITCH ||
    this == Opcode.SPARSE_SWITCH ||
    this in Opcode.IF_EQ..Opcode.IF_LEZ

private data class MethodVisitation(
  val unvisited: List<KotlinMethodSmartStepTarget>,
  val eliminated: List<KotlinMethodSmartStepTarget>,
)

private suspend fun visitMethod(
  targets: List<KotlinMethodSmartStepTarget>,
  debugProcess: DebugProcessImpl,
  method: Method,
  lines: ClosedRange<Int>,
  location: Location,
  dex: Dex,
): MethodVisitation? {
  val debugInfo = method.getDebugInfo()
  if (debugInfo.lineTable.isEmpty()) {
    return null
  }

  val methodBytecode = DexBytecode.fromBytes(method.bytecodes(), debugInfo)
  if (methodBytecode.instructions.isEmpty()) {
    return null
  }

  val inlineCalls = extractInlineCalls(location)
  val targetCodeIndex = location.codeIndex().toUInt()
  val segment =
    DexBytecodeInspectorImpl.findTargetSegment(
      methodBytecode.instructions,
      debugInfo.lineTable,
      inlineCalls.map { it.bciRange },
      lines,
      targetCodeIndex,
    )
  if (segment != null && segment.size < methodBytecode.instructions.size) {
    val segmentVisitation =
      KotlinSmartStepTargetFilterer(targets, debugProcess)
        .visitInstructions(debugProcess, segment, debugInfo.lineTable, inlineCalls, lines, targetCodeIndex, dex)
    if (segmentVisitation.eliminated.all { it.methodInfo.isEqualsNullCall }) {
      return segmentVisitation
    }
  }

  return KotlinSmartStepTargetFilterer(targets, debugProcess)
    .visitInstructions(debugProcess, methodBytecode.instructions, debugInfo.lineTable, inlineCalls, lines, targetCodeIndex, dex)
}

private suspend fun KotlinSmartStepTargetFilterer.visitInstructions(
  debugProcess: DebugProcessImpl,
  instructions: List<Instruction>,
  lineTable: List<LineTableEntry>,
  inlineCalls: List<InlineCallInfo>,
  lines: ClosedRange<Int>,
  targetCodeIndex: UInt,
  dex: Dex,
): MethodVisitation {
  var lineTableIdx = 0
  var currentLineNumber: Int? = null
  var lineEverMatched = false
  var inInline = false
  val sortedInlineCalls = LinkedList(inlineCalls)
  var unvisited: List<KotlinMethodSmartStepTarget>? = null
  for (insn in instructions) {
    if (unvisited == null && insn.index >= targetCodeIndex) {
      unvisited = getUnvisitedTargets()
    }

    while (lineTableIdx < lineTable.size && lineTable[lineTableIdx].index <= insn.index) {
      currentLineNumber = lineTable[lineTableIdx].lineNumber
      lineTableIdx++
    }

    if (currentLineNumber != null && (currentLineNumber - 1) in lines) {
      lineEverMatched = true
      if (insn is InvokeInstruction) {
        val methodInfo = dex.retrieveMethod(insn.methodIndex())
        if (methodInfo != null) {
          visitOrdinaryFunction(methodInfo.owner, methodInfo.name, methodInfo.signature, insn.opcode.name.startsWith("INVOKE_STATIC"))
        }
      }
    }

    if (sortedInlineCalls.isNotEmpty() && lineEverMatched) {
      while (sortedInlineCalls.isNotEmpty() && sortedInlineCalls.first().bciRange.last.toUInt() < insn.index) {
        sortedInlineCalls.pop()
      }
      val inlineCall = sortedInlineCalls.firstOrNull { insn.index.toLong() in it.bciRange }
      if (inlineCall == null) {
        inInline = false
        continue
      } else if (inInline) {
        continue
      }
      inInline = true
      if (inlineCall.isInlineFun) {
        val call = getCalledInlineFunction(debugProcess.positionManager, inlineCall.startLocation)
        if (call != null) {
          visitInlineFunction(call)
        }
      } else {
        visitInlineInvokeCall()
      }
    }
  }
  val eliminated = getUnvisitedTargets()
  return MethodVisitation(unvisited ?: eliminated, eliminated)
}

private val DexMethod.owner: String
  // Drop first 'L' and last ';'
  get() = type.drop(1).dropLast(1)

private val DexMethod.signature: String
  get() = params.joinToString(separator = "", prefix = "(", postfix = ")") + returnType

private fun Opcode.isInvokeStatic(): Boolean {
  return this == Opcode.INVOKE_STATIC || this == Opcode.INVOKE_STATIC_RANGE
}

private fun Opcode.isMoveResult(): Boolean {
  return this == Opcode.MOVE_RESULT || this == Opcode.MOVE_RESULT_WIDE || this == Opcode.MOVE_RESULT_OBJECT
}

private fun Opcode.isReturn(): Boolean {
  return this == Opcode.RETURN_VOID || this == Opcode.RETURN_OBJECT || this == Opcode.RETURN_WIDE || this == Opcode.RETURN
}

private fun Method.getDebugInfo(): DexMethodDebugInfo {
  val lineTable = safeAllLineLocations().map { LineTableEntry(it.codeIndex().toUInt(), it.lineNumber()) }
  return DexMethodDebugInfo(lineTable)
}

// Copied from
// src/org/jetbrains/kotlin/idea/debugger/stepping/smartStepInto/KotlinSmartStepTargetFiltererAdapter.kt
////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
internal data class InlineCallInfo(val isInlineFun: Boolean, val bciRange: LongRange, val startLocation: Location)

private fun extractInlineCalls(location: Location): List<InlineCallInfo> {
  val inlineVariables =
    location.safeMethod()?.getInlineFunctionAndArgumentVariablesToBordersMap()?.map { (k, v) -> ScopedVariable(k, v) }.orEmpty()

  val mergedCalls = mergeCalls(inlineVariables)

  return mergedCalls
    // Filter already visible variables to support smart-step-into while inside an inline function
    .filterNot { location.codeIndex() in it.bciRange }
    .sortedBy { it.bciRange.first }
}

/*
On Dex/ART, D8 register allocation can split a single inline function's marker
variable (e.g. $i$f$foo) into multiple contiguous LocalVariable records.
Merge contiguous ranges of the same variable so that enclosing inline functions
are properly filtered out and inline calls are not split, without absorbing
nested calls to the same inline function (whose ranges strictly overlap).
*/
private fun mergeCalls(inlineVariables: List<ScopedVariable>): List<InlineCallInfo> {
  return inlineVariables
    .groupBy { it.variable.name() }
    .values
    .flatMap { varsWithSameName ->
      val sorted =
        varsWithSameName.sortedWith(
          compareBy<ScopedVariable> { it.scope.start.codeIndex() }.thenByDescending { it.scope.endInclusive.codeIndex() }
        )
      val merged = mutableListOf<InlineCallInfo>()
      sorted.forEach { (variable, scope) ->
        val start = scope.start.codeIndex()
        val end = scope.endInclusive.codeIndex()
        val contiguousIndex = merged.indexOfFirst { start == it.bciRange.last + 1 }
        if (contiguousIndex >= 0) {
          val prev = merged[contiguousIndex]
          merged[contiguousIndex] = prev.copy(bciRange = prev.bciRange.first..maxOf(prev.bciRange.last, end))
        } else {
          merged.add(
            InlineCallInfo(
              isInlineFun = variable.name().isInlineFunctionMarkerVariableName,
              bciRange = start..end,
              startLocation = scope.start,
            )
          )
        }
      }
      merged
    }
}

@Suppress("UnstableApiUsage")
private suspend fun getCalledInlineFunction(positionManager: PositionManagerAsync, location: Location): KtNamedFunction? {
  val sourcePosition = positionManager.safeGetSourcePositionAsync(location) ?: return null
  return readAction { sourcePosition.elementAt?.parentOfType<KtNamedFunction>() }
}

private data class ScopedVariable(val variable: LocalVariable, val scope: ClosedRange<Location>)

/**
 * Returns the last instruction of the last line in the source code.
 *
 * Note that this is not the same as getting the last instruction of the bytecode. For example:
 * ```
 * fun headAndTail(s: Set<Int>): Pair<Int, Int>? {
 *   val head = s.firstOrNull() ?: return null
 *   val tail = s.last()
 *   return Pair(head, tail)
 * }
 * ```
 *
 * Generates code (opcode arguments removed for readability):
 * ```
 *     3:  0000: move-object
 *         0001: check-cast
 *         0003: invoke-static
 *         0006: move-result-object
 *         0007: check-cast
 *         0009: if-eqz
 *         000b: invoke-virtual
 *         000e: move-result
 *     4:  000f: move-object
 *         0010: check-cast
 *         0012: invoke-static
 *         0015: move-result-object
 *         0016: check-cast
 *         0018: invoke-virtual
 *         001b: move-result
 *     5:  001c: new-instance
 *         001e: invoke-static
 *         0021: move-result-object
 *         0022: invoke-static
 *         0025: move-result-object
 *         0026: invoke-direct
 *         0029: return-object
 *     3:  002a: const/4
 *         002b: return-object
 * ```
 *
 * Notice that the last instruction on the bytecode is on source line 3 while the last source line is 5
 */
private fun DexBytecode.getLastInstructionOfLastLine(): Instruction? {
  val lastLine = debugInfo.lineTable.maxOfOrNull { it.lineNumber } ?: return null
  return instructionsForLineNumber(lastLine).lastOrNull()
}
