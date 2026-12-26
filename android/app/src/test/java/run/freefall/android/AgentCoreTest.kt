package run.freefall.android.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCoreTest {
    @Test
    fun parsesAllCommandKinds() {
        val cmds = CommandParser.parseLines(
            """
            tap #3
            click 120 340
            type #2 "hello \"world\""
            scroll 500 900 0 400
            open "YouTube"
            press back
            say "Opening now"
            done "Finished"
            """.trimIndent()
        )
        assertEquals(8, cmds.size)
        assertEquals(FreefallCommand.PressElement(3), cmds[0])
        assertEquals(FreefallCommand.Click(120f, 340f, 1), cmds[1])
        assertEquals(FreefallCommand.TypeText("hello \"world\"", 2), cmds[2])
        assertEquals(FreefallCommand.Scroll(500f, 900f, 0f, 400f), cmds[3])
        assertEquals(FreefallCommand.Open("YouTube"), cmds[4])
        assertEquals(FreefallCommand.PressKey("back"), cmds[5])
        assertEquals(FreefallCommand.Say("Opening now"), cmds[6])
        assertEquals(FreefallCommand.Done("Finished"), cmds[7])
    }

    @Test
    fun matchesInstantCommandsWithoutModel() {
        val scroll = InstantCommands.match("Please scroll down", 1080, 2400)
        assertNotNull(scroll)
        assertTrue(scroll!!.first() is FreefallCommand.Scroll)

        val open = InstantCommands.match("open YouTube", 1080, 2400)
        assertEquals(FreefallCommand.Open("YouTube"), open?.first())

        val complex = InstantCommands.match("open YouTube and play doomsday trailer in tamil", 1080, 2400)
        assertNull(complex)
    }

    @Test
    fun safetyGateProtectsPasswordsAndRiskyActions() {
        val elements = listOf(
            UiElement(1, "EditText", "", 0, 0, 400, 100, true, true, false, true, isPassword = true),
            UiElement(2, "Button", "Delete account", 0, 200, 400, 300, true, false, false, false, isPassword = false),
            UiElement(3, "Button", "Search", 0, 400, 400, 500, true, false, false, false, isPassword = false),
        )
        assertTrue(SafetyGate.evaluate(FreefallCommand.TypeText("secret", 1), elements, true) is GateDecision.Deny)
        assertTrue(SafetyGate.evaluate(FreefallCommand.PressElement(2), elements, true) is GateDecision.Confirm)
        assertEquals(GateDecision.Allow, SafetyGate.evaluate(FreefallCommand.PressElement(3), elements, true))
    }
}
