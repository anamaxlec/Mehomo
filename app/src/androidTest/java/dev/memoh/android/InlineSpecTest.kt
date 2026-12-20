package dev.memoh.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.memoh.core.designsystem.theme.MemohTheme
import dev.memoh.feature.chat.components.LocalSpecPrompt
import dev.memoh.feature.chat.components.TextBlock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InlineSpecTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun await(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun selectingAValueUpdatesTheSegmentSharesAndRespectsAnExplicitReset() {
        val spec = """
            {"op":"add","path":"/state","value":{"amount":"10"}}
            {"op":"add","path":"/root","value":"plan"}
            {"op":"add","path":"/elements/plan","value":{"type":"Stack","children":["selector","bars","reset"]}}
            {"op":"add","path":"/elements/selector","value":{"type":"Select","props":{"value":{"${'$'}bindState":"/amount"},"options":[{"value":"10","label":"试用"},{"value":"30","label":"标准"}]}}}
            {"op":"add","path":"/elements/bars","value":{"type":"SegmentedBar","props":{"items":[{"label":"已用","value":{"${'$'}state":"/amount"}},{"label":"剩余","value":10}],"unit":"GB"}}}
            {"op":"add","path":"/elements/reset","value":{"type":"Button","props":{"label":"重置"},"on":{"press":{"action":"setState","params":{"statePath":"/amount","value":"10"}}}}}
        """.trimIndent()
        compose.setContent { MemohTheme { Surface { TextBlock("```spec\n$spec\n```") } } }
        await("试用")
        compose.onNodeWithText("试用").performClick()
        compose.onNodeWithText("标准").performClick()
        await("30GB")
        compose.onNodeWithText("%.1f%%".format(75.0)).assertIsDisplayed()
        compose.onNodeWithText("重置").performClick()
        await("试用")
        compose.onAllNodesWithText("%.1f%%".format(50.0)).assertCountEquals(2)
    }

    @Test fun streamingCardKeepsTheChoiceAndOnlyStagesPromptOnPress() {
        val start = """
            {"op":"add","path":"/root","value":"card"}
            {"op":"add","path":"/state/price","value":"5"}
            {"op":"add","path":"/elements/card","value":{"type":"Card","props":{"title":"印刷估价"},"children":["paper","cost","ask","link"]}}
            {"op":"add","path":"/elements/paper","value":{"type":"Segmented","props":{"label":"纸张","value":{"${'$'}bindState":"/price"},"options":[{"value":"5","label":"普通纸"},{"value":"8","label":"铜版纸"}]}}}
        """.trimIndent()
        val end = """
            {"op":"add","path":"/elements/cost","value":{"type":"Metric","props":{"label":"100 份总价","value":{"${'$'}concat":[{"${'$'}math":"multiply","a":{"${'$'}state":"/price"},"b":100}," 元"]}}}}
            {"op":"add","path":"/elements/ask","value":{"type":"Button","props":{"label":"询问运费"},"on":{"press":{"action":"sendPrompt","params":{"prompt":"单价 ${'$'}{/price}，运费多少？"}}}}}
            {"op":"add","path":"/elements/link","value":{"type":"Button","props":{"label":"无效链接"},"on":{"press":{"action":"openUrl","params":{"url":"javascript:alert(1)"}}}}}
        """.trimIndent()
        var prompt: String? = null
        val finished = mutableStateOf(false)
        compose.setContent {
            MemohTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalSpecPrompt provides { prompt = it }) {
                        Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            TextBlock("```spec\n$start\n" + if (finished.value) "$end\n```" else "",
                                streaming = !finished.value)
                        }
                    }
                }
            }
        }
        await("铜版纸")
        compose.onNodeWithText("铜版纸").performClick()
        compose.runOnIdle { finished.value = true }
        await("800 元")
        compose.onNodeWithText("无效链接").assertIsNotEnabled()
        assertNull(prompt)
        compose.onNodeWithText("询问运费").performClick()
        compose.runOnIdle { assertEquals("单价 8，运费多少？", prompt) }
        compose.onNodeWithText("普通纸").performClick()
        await("500 元")
    }
}
