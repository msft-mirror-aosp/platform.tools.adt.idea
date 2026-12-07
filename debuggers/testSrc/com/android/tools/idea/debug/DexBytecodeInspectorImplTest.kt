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
package com.android.tools.idea.debug

import com.google.common.truth.Truth.assertThat
import com.sun.jdi.Location
import com.sun.jdi.Method
import kexter.Instruction
import kexter.LineTableEntry
import kexter.Opcode
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class DexBytecodeInspectorImplTest {
  private val inspector = DexBytecodeInspectorImpl()

  @Test
  fun findTargetSegment_excludesEarlierFinallyCopyAndCatchInlineCall() {
    // Mirrors D8 layout for try / catch / finally with inline calls:
    //   0..2:  try (line 68)
    //   3..6:  finally copy 1 (<any>, line 87, ends with throw)
    //   7..9:  catch (line 70/78, ends with inline call at 9)
    //   10..13: finally copy 2 (normal, line 87, with inline calls at 11 and 13)
    //   14:    return-void (line 89)
    val instructions =
      listOf(
        insn(0, Opcode.NOP),
        insn(1, Opcode.CONST_4),
        insn(2, Opcode.THROW),
        insn(3, Opcode.MOVE_EXCEPTION),
        insn(4, Opcode.CONST_4),
        insn(5, Opcode.NOP),
        insn(6, Opcode.THROW),
        insn(7, Opcode.MOVE_EXCEPTION),
        insn(8, Opcode.CONST_4),
        insn(9, Opcode.NOP),
        insn(10, Opcode.CONST_4),
        insn(11, Opcode.NOP),
        insn(12, Opcode.CONST_4),
        insn(13, Opcode.NOP),
        insn(14, Opcode.RETURN_VOID),
      )
    val lineTable =
      listOf(
        LineTableEntry(0u, 68),
        LineTableEntry(3u, 87),
        LineTableEntry(5u, 123), // inline call in finally copy 1
        LineTableEntry(6u, 87),
        LineTableEntry(7u, 70),
        LineTableEntry(8u, 78),
        LineTableEntry(9u, 113), // trailing inline call in catch
        LineTableEntry(10u, 87),
        LineTableEntry(11u, 114), // inline call 1 in finally copy 2
        LineTableEntry(12u, 87),
        LineTableEntry(13u, 119), // inline call 2 in finally copy 2
        LineTableEntry(14u, 89),
      )
    val inlineRanges = listOf(5L..5L, 9L..9L, 11L..11L, 13L..13L)

    val segment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = inlineRanges,
        lines = 86..86, // 0-based for line 87
        targetCodeIndex = 10u,
      )

    assertThat(segment?.map { it.index }).containsExactly(10u, 11u, 12u, 13u).inOrder()

    // Stopping midway through finally copy 2 returns the same segment so earlier calls in copy 2
    // are still filtered out while copy 1 remains excluded.
    val midSegment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = inlineRanges,
        lines = 86..86,
        targetCodeIndex = 12u,
      )

    assertThat(midSegment?.map { it.index }).containsExactly(10u, 11u, 12u, 13u).inOrder()
  }

  @Test
  fun findTargetSegment_separatesAdjacentFinallyCopiesAtReturnAndMoveException() {
    // Two finally copies on the same line with no intervening source line:
    //   0..2: normal finally copy ending with return-void
    //   3..5: exception finally copy starting with move-exception and ending with throw
    val instructions =
      listOf(
        insn(0, Opcode.CONST_4),
        insn(1, Opcode.NOP),
        insn(2, Opcode.RETURN_VOID),
        insn(3, Opcode.MOVE_EXCEPTION),
        insn(4, Opcode.CONST_4),
        insn(5, Opcode.THROW),
      )
    val lineTable = listOf(LineTableEntry(0u, 20))

    val segment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = emptyList(),
        lines = 19..19,
        targetCodeIndex = 4u,
      )

    assertThat(segment?.map { it.index }).containsExactly(3u, 4u, 5u).inOrder()
  }

  @Test
  fun findTargetSegment_doesNotSplitOnInternalBranchOrGoto() {
    // if (cond) a() else b() on a single line
    val instructions =
      listOf(
        insn(0, Opcode.IF_EQZ),
        insn(1, Opcode.CONST_4),
        insn(2, Opcode.GOTO),
        insn(3, Opcode.CONST_4),
        insn(4, Opcode.RETURN_VOID),
      )
    val lineTable = listOf(LineTableEntry(0u, 10))

    val segment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = emptyList(),
        lines = 9..9,
        targetCodeIndex = 3u,
      )

    assertThat(segment?.map { it.index }).containsExactly(0u, 1u, 2u, 3u, 4u).inOrder()
  }

  @Test
  fun findTargetSegment_doesNotSplitOnThrowOrMoveExceptionInsideInlineCall() {
    // e.g. foo(runCatching { a() }, bar()) on line 20 where runCatching (1..3) has move-exception
    // and throw inside its inlined body.
    val instructions =
      listOf(
        insn(0, Opcode.CONST_4),
        insn(1, Opcode.MOVE_EXCEPTION),
        insn(2, Opcode.NOP),
        insn(3, Opcode.THROW),
        insn(4, Opcode.CONST_4),
        insn(5, Opcode.RETURN_VOID),
      )
    val lineTable =
      listOf(
        LineTableEntry(0u, 20),
        LineTableEntry(1u, 100), // inside inline helper
        LineTableEntry(4u, 20),
      )

    val segment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = listOf(1L..3L),
        lines = 19..19,
        targetCodeIndex = 4u,
      )

    assertThat(segment?.map { it.index }).containsExactly(0u, 1u, 2u, 3u, 4u, 5u).inOrder()
  }

  @Test
  fun findTargetSegment_returnsNullWhenTargetOutsideLines() {
    val instructions = listOf(insn(0, Opcode.NOP), insn(1, Opcode.RETURN_VOID))
    val lineTable = listOf(LineTableEntry(0u, 10))

    val segment =
      DexBytecodeInspectorImpl.findTargetSegment(
        instructions = instructions,
        lineTable = lineTable,
        inlineRanges = emptyList(),
        lines = 19..19,
        targetCodeIndex = 0u,
      )

    assertThat(segment).isNull()
  }

  @Test
  fun removeSameLineLocations_singleLocationReturnsAsIs() {
    val loc = mockLocation(0)
    val method = mock<Method>()

    assertThat(inspector.removeSameLineLocations(method, listOf(loc))).containsExactly(loc)
  }

  @Test
  fun removeSameLineLocations_collapsesLocationsInSameBasicBlock() {
    // 0: nop, 1: nop, 2: nop, 3: return-void
    val method = mockMethod(byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x0E, 0x00))
    val loc0 = mockLocation(0)
    val loc1 = mockLocation(1)
    val loc2 = mockLocation(2)

    assertThat(inspector.removeSameLineLocations(method, listOf(loc2, loc0, loc1))).containsExactly(loc0)
  }

  @Test
  fun removeSameLineLocations_keepsBranchTargetAndPostBranchBlocks() {
    // 0: nop, 1: nop, 2: goto +2 (-> 4), 3: nop, 4: nop (branch target), 5: nop, 6: return-void
    val method =
      mockMethod(
        byteArrayOf(
          0x00,
          0x00, // 0: nop
          0x00,
          0x00, // 1: nop
          0x28,
          0x02, // 2: goto +2 (-> 4)
          0x00,
          0x00, // 3: nop
          0x00,
          0x00, // 4: nop (branch target)
          0x00,
          0x00, // 5: nop
          0x0E,
          0x00, // 6: return-void
        )
      )
    val loc0 = mockLocation(0)
    val loc1 = mockLocation(1)
    val loc3 = mockLocation(3)
    val loc4 = mockLocation(4)
    val loc5 = mockLocation(5)

    assertThat(inspector.removeSameLineLocations(method, listOf(loc0, loc1, loc3, loc4, loc5))).containsExactly(loc0, loc3, loc4).inOrder()
  }

  @Test
  fun removeSameLineLocations_startsNewBlockAtBranchTargetAfterNonTerminatingInstruction() {
    // 0: if-eqz v0, +3 (-> 3, indices 0..1), 2: nop (fall-through), 3: nop (branch target), 4: nop, 5: return-void
    val method =
      mockMethod(
        byteArrayOf(
          0x38,
          0x00,
          0x03,
          0x00, // 0: if-eqz v0, +3 (-> 3)
          0x00,
          0x00, // 2: nop (fall-through)
          0x00,
          0x00, // 3: nop (branch target)
          0x00,
          0x00, // 4: nop
          0x0E,
          0x00, // 5: return-void
        )
      )
    val loc2 = mockLocation(2)
    val loc3 = mockLocation(3)
    val loc4 = mockLocation(4)

    assertThat(inspector.removeSameLineLocations(method, listOf(loc2, loc3, loc4))).containsExactly(loc2, loc3).inOrder()
  }

  @Test
  fun removeSameLineLocations_keepsFirstLocationPerBasicBlockAfterReturnAndThrow() {
    // 0: nop, 1: return-void, 2: nop, 3: throw v0, 4: nop, 5: return-void
    val method =
      mockMethod(
        byteArrayOf(
          0x00,
          0x00, // 0: nop
          0x0E,
          0x00, // 1: return-void
          0x00,
          0x00, // 2: nop
          0x27,
          0x00, // 3: throw v0
          0x00,
          0x00, // 4: nop
          0x0E,
          0x00, // 5: return-void
        )
      )
    val loc0 = mockLocation(0)
    val loc2 = mockLocation(2)
    val loc4 = mockLocation(4)

    assertThat(inspector.removeSameLineLocations(method, listOf(loc0, loc2, loc4))).containsExactly(loc0, loc2, loc4).inOrder()
  }

  @Test
  fun removeSameLineLocations_startsNewBlockAtMoveException() {
    // 0: nop, 1: move-exception v0, 2: nop, 3: return-void
    val method =
      mockMethod(
        byteArrayOf(
          0x00,
          0x00, // 0: nop
          0x0D,
          0x00, // 1: move-exception v0
          0x00,
          0x00, // 2: nop
          0x0E,
          0x00, // 3: return-void
        )
      )
    val loc0 = mockLocation(0)
    val loc1 = mockLocation(1)
    val loc2 = mockLocation(2)

    assertThat(inspector.removeSameLineLocations(method, listOf(loc0, loc1, loc2))).containsExactly(loc0, loc1).inOrder()
  }

  @Test
  fun removeSameLineLocations_outOfRangeCodeIndexReturnsOriginalLocations() {
    // 0: nop, 1: return-void
    val method = mockMethod(byteArrayOf(0x00, 0x00, 0x0E, 0x00))
    val locNeg = mockLocation(-1)
    val loc0 = mockLocation(0)
    val locTrailing = mockLocation(5)

    assertThat(inspector.removeSameLineLocations(method, listOf(locNeg, loc0))).containsExactly(locNeg, loc0).inOrder()
    assertThat(inspector.removeSameLineLocations(method, listOf(loc0, locTrailing))).containsExactly(loc0, locTrailing).inOrder()
  }

  private fun insn(index: Int, opcode: Opcode): Instruction = Instruction.from(opcode, index.toUInt(), ByteArray(0))

  private fun mockMethod(bytecodes: ByteArray): Method = mock<Method>().also { whenever(it.bytecodes()).thenReturn(bytecodes) }

  private fun mockLocation(codeIndex: Long): Location = mock<Location>().also { whenever(it.codeIndex()).thenReturn(codeIndex) }
}
