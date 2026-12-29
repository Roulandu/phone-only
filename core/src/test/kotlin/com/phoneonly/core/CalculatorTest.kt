package com.phoneonly.core

import org.junit.Assert.*
import org.junit.Test

class CalculatorTest {
    @Test fun previewAndForgedSubmissionCannotPass() {
        val c = Calculator("7×8")
        assertEquals(Outcome.Abort,c.submit("56","56"))
        for ((key,exp) in listOf("7" to "7","×" to "7×","8" to "7×8")) {
            assertEquals(Outcome.Changed,c.accept(key,exp,"56"))
        }
        assertEquals(Outcome.Abort,c.submit("56","56"))
        assertFalse(c.verifyClick("=","","55"))
        assertEquals(Outcome.Changed,c.accept("=","","56"))
        assertEquals(Outcome.Abort,c.submit("55","56"))
        assertEquals(Outcome.Verified,c.submit("56","56"))
    }
    @Test fun dynamicTargetAndNoAnswerLeak() {
        val model = Calculator("6×9")
        val keys = listOf("6","9","×","=","C")
        val one = Board("","",keys,1)
        val two = Board("","",keys.reversed(),2)
        assertTrue(one.targets.keys.intersect(two.targets.keys).isEmpty())
        assertFalse("C" in one.targets.values)
        assertFalse(model.prompt(one).contains("54"))
        assertEquals(Outcome.Retry,model.accept("6","",""))
        assertEquals("",model.trace)
        assertTrue(model.grammar(two).gbnf.contains("target ::= "))
    }
    @Test fun candidatesIncludeAllOptionsAndPreserveStringTargets() {
        val model = Calculator("2×8")
        val keys = "0123456789×=".map { it.toString() }
        val digits = model.grammar(Board("","",keys,1)).gbnf.lines().first { it.startsWith("target ::=") }
        assertEquals(10,digits.split(" | ").size)
        assertTrue(digits.contains("\\\"100\\\""))
        val ops = model.grammar(Board("2","",keys,2)).gbnf.lines().first { it.startsWith("target ::=") }
        assertEquals(2,ops.split(" | ").size)
        assertTrue(ops.contains("210") && ops.contains("211"))
    }
    @Test fun sixForms() {
        assertEquals(Action.Click("12"),parseAction("""{"action":"click","target":"12"}"""))
        assertEquals(Action.Type("1","文"),parseAction("""{"action":"type","target":"1","text":"文"}"""))
        assertEquals(Action.Swipe("up","long"),parseAction("""{"action":"swipe","direction":"up","distance":"long"}"""))
        assertEquals(Action.Back,parseAction("""{"action":"back"}"""))
        assertEquals(Action.Wait(5000),parseAction("""{"action":"wait","ms":5000}"""))
        assertEquals(Action.Submit("9"),parseAction("""{"action":"submit","result":"9"}"""))
        assertNull(parseAction("""{"action":"wait","ms":5001}"""))
        assertNull(parseAction("""{"action":"back"} hello"""))
    }
}
