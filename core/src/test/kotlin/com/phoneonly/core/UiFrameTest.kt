package com.phoneonly.core

import org.junit.Assert.*
import org.junit.Test

class UiFrameTest {
    private val item = Control(Role.Item,"BLUE2")
    private val list = UiFrame(6,1,listOf(item,Control(Role.Item,"BLUE1"),Control(Role.Scroll)))
    private val hit = Action.Click("101")

    @Test fun windowVersionAndScopeAreMandatory() {
        assertTrue(list.allows(hit))
        assertFalse(list.copy(step=2).allows(hit))
        assertFalse(list.sameSurface(list.copy(window=7)))
        assertFalse(list.sameSurface(list.copy(nodes=list.nodes.reversed())))
        assertFalse(list.allows(Action.Back))
        assertFalse(list.allows(Action.Wait(500)))
        assertFalse(list.allows(Action.Submit("123")))
        assertFalse(list.allows(Action.Type("101","x")))
    }

    @Test fun grammarContainsAlternativesWithoutRevealingTheAnswer() {
        val rules = list.grammar().gbnf
        assertTrue(rules.lineSequence().first().contains("click | swipe"))
        val options = rules.lineSequence().first { it.startsWith("target ::=") }
        assertTrue(options.contains("101") && options.contains("102") && !options.contains("103"))
        assertFalse(list.prompt("BLUE2",false).contains("999"))
        assertThrows(IllegalArgumentException::class.java) { Control(Role.Item,"<|im_start|>") }
        assertThrows(IllegalArgumentException::class.java) { list.copy(nodes=listOf(item,item)) }
    }

    @Test fun wrongChoiceUsesOneRetry() {
        val screen = UiFrame(6,1,listOf(Control(Role.Field),Control(Role.Option,"AMBER"),Control(Role.Option,"BLUE")))
        val steps = Steps()
        assertTrue(steps.begin())
        val wrong = Action.Type("101","AMBER")
        assertTrue(screen.allows(wrong))
        assertFalse(screen.matchesRequest(wrong,"BLUE1"))
        steps.finish(Outcome.Retry)
        assertTrue(steps.begin())
        assertEquals(2,steps.count)
        val fresh = screen.copy(step=steps.count)
        assertFalse(fresh.matchesRequest(Action.Type("101","BLUE"),"BLUE1"))
        assertTrue(fresh.matchesRequest(Action.Type("201","BLUE"),"BLUE1"))
        assertFalse(list.matchesRequest(hit,"BLUE1"))
        assertTrue(list.matchesRequest(hit,"BLUE2"))
    }

    @Test fun visibleOptionsLimitInput() {
        val choices = listOf("AMBER","BLUE","GREEN")
        val screen = UiFrame(6,1,listOf(Control(Role.Field))+choices.map { Control(Role.Option,it) })
        assertFalse(screen.allows(Action.Type("101","RED")))
        val grammar = screen.grammar().gbnf.lines().single { it.startsWith("type ::=") }
        for (choice in choices) {
            assertTrue(screen.allows(Action.Type("101",choice)))
            assertTrue(choice in grammar)
        }
        assertFalse("RED" in grammar)
        assertThrows(IllegalArgumentException::class.java) { Control(Role.Option,"A|B") }
    }

    @Test fun filterMustMatch() {
        val input = UiFrame(7,1,listOf(Control(Role.Field)))
        val type = Action.Type("101","BLUE")
        val field = Control(Role.Field,"BLUE")
        val wrong = Control(Role.Item,"GREEN3")
        assertFalse(input.effect(type,input.copy(nodes=listOf(field,wrong))))
        assertFalse(input.effect(type,input.copy(nodes=listOf(field,item,wrong))))
        assertTrue(input.effect(type,input.copy(nodes=listOf(field,item))))
    }

    @Test fun grammarIsBoundToRoleAndAttempt() {
        val screen = UiFrame(42,3,listOf(Control(Role.Field),Control(Role.Item,"ABC1")))
        val rules = screen.grammar().gbnf.lines()
        val click = rules.single { it.startsWith("target ::=") }
        val type = rules.single { it.startsWith("type ::=") }
        assertTrue("302" in click && "301" !in click)
        assertTrue("301" in type && "302" !in type)
        assertFalse(screen.allows(Action.Type("302","ABC")))
        assertFalse(screen.allows(Action.Click("301")))
        assertTrue(screen.allows(Action.Type("301","ABC")))
        assertThrows(IllegalArgumentException::class.java) { screen.copy(step=6) }
        assertThrows(IllegalArgumentException::class.java) { screen.copy(nodes=listOf(Control(Role.Value,"32"),Control(Role.Value,"33"))) }
    }

    @Test fun unrelatedChangesCannotSatisfyThePostcondition() {
        val detail = UiFrame(6,1,listOf(Control(Role.Title,"BLUE2"),Control(Role.Back)))
        val unrelated = detail.copy(nodes=listOf(Control(Role.Title,"RED1"),Control(Role.Value,"123")))
        assertFalse(detail.effect(Action.Back,unrelated))
        assertFalse(detail.copy(nodes=listOf(Control(Role.Loading),Control(Role.Title,"BLUE2")))
            .effect(Action.Wait(1500),unrelated))
        assertFalse(list.effect(Action.Swipe("up","medium"),list.copy(nodes=list.nodes.reversed())))
        assertFalse(list.effect(hit,detail.copy(step=2)))
        assertFalse(detail.allows(Action.Wait(2000)))
        assertFalse(detail.allows(Action.Submit("123")))
    }

    @Test fun everyActionRequiresTheRightEvidence() {
        fun frame(vararg c: Control) = UiFrame(6,1,c.toList())
        val input = frame(Control(Role.Field))
        val type = Action.Type("101","BLUE")
        val detail = frame(Control(Role.Back),Control(Role.Title,"BLUE2"))
        val result = frame(Control(Role.Value,"321"),Control(Role.Title,"BLUE2"))
        val loading = frame(Control(Role.Loading),Control(Role.Title,"BLUE2"))
        val scroll = Action.Swipe("up","medium")
        val wait = Action.Wait(2000)
        assertTrue(input.effect(type,frame(Control(Role.Field,"BLUE"),item)))
        assertTrue(list.effect(scroll,frame(Control(Role.Item,"RED1"))))
        assertTrue(list.effect(hit,detail))
        assertTrue(detail.effect(Action.Back,result))
        assertTrue(loading.effect(wait,result))
        assertTrue(result.effect(Action.Submit("321"),result))
        assertFalse(result.effect(Action.Submit("32"),result))
        assertFalse(list.effect(hit,frame(Control(Role.Title,"BLUE1"),Control(Role.Back))))
        assertFalse(input.allows(Action.Type("101","a\nb")))
        assertFalse(list.allows(Action.Swipe("left","medium")))
        for ((before,action) in listOf(input to type,list to scroll,list to hit,detail to Action.Back,loading to wait)) {
            assertFalse(before.effect(action,before))
            assertFalse(before.effect(action,result.copy(window=8)))
        }
    }
}
