package dev.memoh.feature.chat.components

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SpecDocumentTest {
    private val start = """
        {"op":"add","path":"/root","value":"panel"}
        {"op":"add","path":"/state/count","value":3}
        {"op":"add","path":"/elements/panel","value":{"type":"Card","children":["total"]}}
    """.trimIndent() + "\n"
    private val item = """{"op":"add","path":"/elements/total","value":{"type":"Metric","props":{"value":{"${'$'}math":"multiply","a":{"${'$'}state":"/count"},"b":5}}}}"""
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun streamedFragmentsAndReplacementsDoNotMutatePublishedTrees() {
        val compiler = SpecCompiler()
        val partial = requireNotNull(compiler.update(start + item.take(12) + "\n", true))
        val complete = requireNotNull(compiler.update(start + item, true))
        val changed = requireNotNull(compiler.update(start + item + "\n" +
            """{"op":"replace","path":"/elements/total/props/value/b","value":2}""", false))
        fun amount(doc: SpecDocument) = SpecValues(doc.state).resolve(
            doc.elements.getValue("total").jsonObject["props"]).jsonObject.field("value")
        assertFalse("total" in partial.elements)
        assertEquals("15", amount(complete))
        assertEquals("6", amount(changed))
        assertNull(compiler.update(start, false))
        assertEquals("15", amount(requireNotNull(compiler.update(start + item, false))))
    }

    @Test fun invalidGraphsAndIncompleteFinalPatchesFallBackToSource() {
        val compiler = SpecCompiler()
        assertNull(compiler.update(start + item.dropLast(1), false))
        assertNull(compiler.update(start + item.replace("Metric", "WebView"), false))
        assertNull(compiler.update(start.replace("total", "panel"), false))
        assertNull(compiler.update(start + item + "\n" +
            """{"op":"add","path":"/state/__proto__/x","value":42}""", false))
        assertNull(compiler.update(" ".repeat(200_000), false))
        assertNull(compiler.update("""{"op":"add","path":"/elements/a","value":{"type":"Stack","children":["a"]}}""", false))
    }

    @Test fun oversizedAndAmplifiedWidgetsFallBackToSource() {
        val compiler = SpecCompiler()
        val header = """{"op":"add","path":"/elements/root","value":{"type":"Accordion","props":{"items":[{"value":"x"},{"value":"x"}]}}}"""
        assertNull(compiler.update(header, false))
        assertNull(compiler.update(start + item + "\n" + """{"op":"add","path":"/state/a","value":""" +
            "[".repeat(500) + "0" + "]".repeat(500) + "}", false))
        assertFalse(json("""{"rows":[${List(81) { "{}" }.joinToString()}]}""").withinDisplayLimits("Table"))
        assertEquals("", SpecValues(emptyProps).prompt(json("""{"prompt":" /reset "}""")))
    }

    @Test fun stackedSeriesAccumulateGainsAndLossesSeparately() {
        assertEquals(listOf(5.0, -1.0, 8.0, -7.0), stackedEnds(listOf(5.0, -1.0, 3.0, -6.0)))
    }

    @Test fun interactiveValuesAndPromptAreDerivedFromWidgetState() {
        val state = json("""{"qty":1,"plan":"A","private":"hidden"}""").withValue("/qty", JsonPrimitive(4))
        val v = SpecValues(state)
        assertTrue(v.visible(json("""{"${'$'}state":"/qty","gte":4}""")))
        assertFalse(v.visible(json("""{"${'$'}state":"/plan","eq":"B"}""")))
        assertEquals("OK", v.resolve(json("""{"${'$'}cmp":"gt","a":{"${'$'}state":"/qty"},"b":3,"${'$'}then":"OK","${'$'}else":"No"}""")).scalar())
        assertEquals(JsonNull, v.resolve(json("""{"${'$'}math":"divide","a":1,"b":0}""")))
        assertEquals("4 pcs", v.resolve(json("""{"${'$'}concat":[{"${'$'}bindState":"/qty"}," pcs"]}""")).scalar())
        assertEquals("报价 4\n- plan: A", v.prompt(json("""{"prompt":"报价 ${'$'}{/qty}","statePaths":["/qty","/plan"]}""")))
    }
}
