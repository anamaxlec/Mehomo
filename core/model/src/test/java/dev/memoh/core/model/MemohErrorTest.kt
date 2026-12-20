package dev.memoh.core.model

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MemohErrorTest {
    @Test fun v103FailuresKeepTheirSpecificReasonsAndSafeFallbacks() {
        assertTrue(MemohError("auth.account_inactive", status = 403).text().contains("停用"))
        assertTrue(MemohError("auth.invalid_credentials", status = 401).text().contains("密码"))
        assertTrue(MemohError("session.fork_runtime_unsupported", status = 409).text().contains("分叉"))
        assertTrue(MemohError("workspace_target.offline", status = 409).text().contains("离线"))
        assertTrue(MemohError("workspace_file.already_exists", status = 409).text().contains("同名"))
        assertEquals(errorMessage("http.service_unavailable"), MemohError.parse("{}", 503).text())
        assertEquals(errorMessage("http.bad_gateway"), MemohError.parse("{}", 502).text())
        assertFalse(errorMessage("external_runtime.reported", mapOf("message" to "private")).contains("private"))
    }

    @Test fun paymentRequiredIsNotReportedAsAnInvalidRequest() {
        assertTrue(MemohError.parse("{}", 402).text().contains("余额或配额"))
        assertEquals("模型服务账户的余额或配额已用尽。", MemohError.parse("""{"code":"agent.provider_quota_exhausted","status":402}""").text())
    }
    @Test fun problemAndNestedLegacyFeedbackKeepArgsAndDiagnostics() {
        val problem = MemohError.parse("""{"type":"about:blank","status":422,"code":"request.field_invalid","args":{"field":"max_output_tokens"},"detail":"private upstream text","request_id":"request-1","trace_id":"trace-1"}""")
        assertEquals("max_output_tokens 的值无效。", problem.text())
        assertEquals("request-1", problem.requestId)
        assertEquals("trace-1", problem.traceId)
        val legacy = MemohError.parse("""{"response":{"data":{"feedback":{"error_code":"agent_dependency_missing","args":{"dep_id":"codex"},"i18n_key":"untrusted.key","message":"private text"}}}}""")
        assertTrue(legacy.text().contains("codex 尚未安装"))
        assertEquals(ErrorAction.Dependencies, legacy.action)
    }
    @Test fun unknownCodesNeverExposeServerTextOrUseTheFaultAsAnHttpStatus() {
        for (status in listOf(400, 403, 404, 429, 500, 504, 524)) {
            val error = MemohError.parse("""{"code":"future.error","message":"do not show this","fault":"client"}""", status)
            assertFalse(error.text().contains("do not show"))
            assertFalse(error.text().contains("future.error"))
            assertTrue(error.text().isNotBlank())
        }
        assertTrue(MemohError("unknown", status = 429).text().contains("过于频繁"))
        assertTrue(MemohError("unknown", status = 500, fault = "client").text().contains("服务器出错"))
    }
    @Test fun cancellationIsQuietAcrossHttpAndStreams() {
        assertEquals("", MemohError.parse("{}", 499).text())
        assertEquals("", MemohError("future", fault = "canceled").text())
        assertEquals("", errorMessage("canceled"))
        assertEquals("", errorMessage("runtime_control.cancelled"))
        val event = Json.decodeFromString<UIStreamEvent>("""{"type":"run_rejected","code":"canceled","fault":"canceled","args":{},"request_id":"r"}""")
        assertEquals("", event.problem.text())
        assertEquals("r", event.problem.requestId)
    }
    @Test fun streamFeedbackMayBeAnObjectOrAnOlderString() {
        val modern = Json.decodeFromString<UIStreamEvent>("""{"type":"error","feedback":{"code":"session_runtime.session_busy"}}""")
        assertTrue(modern.problem.text().contains("上一条消息"))
        val legacy = Json.decodeFromString<UIStreamEvent>("""{"type":"error","feedback":"old text","message":"private exception"}""")
        assertEquals(errorMessage("internal"), legacy.problem.text())
    }
    @Test fun diagnosticIdsStayWithTheirOperationAndProviderErrorsOpenSettings() {
        val nested = MemohError.parse("""{"traceId":"response-trace","error":{"code":"agent.provider_auth_failed","requestId":"operation-request"}}""")
        assertEquals("operation-request", nested.requestId)
        assertNull(nested.traceId)
        assertEquals(ErrorAction.Providers, nested.action)
        val frame = Json.decodeFromString<UIStreamEvent>("""{"type":"error","request_id":"frame-request","feedback":{"code":"agent.provider_quota_exhausted","trace_id":"nested-trace"}}""")
        assertEquals("frame-request", frame.problem.requestId)
        assertNull(frame.problem.traceId)
        assertEquals(ErrorAction.Providers, frame.problem.action)
        val message = Json.decodeFromString<UIMessage>("""{"type":"error","id":1,"code":"agent.provider_request_rejected","trace_id":"stored-trace"}""")
        assertEquals("stored-trace", message.problem.traceId)
        assertEquals(ErrorAction.Providers, message.problem.action)
        assertNull(MemohError("agent.provider_rate_limited").action)
    }
    @Test fun desktopPreparationUsesTheSameCodeArgsAndCancellationRules() {
        val event = Json.decodeFromString<DisplayPrepareEvent>("""{"type":"error","code":"request.field_required","args":{"field":"desktop"},"request_id":"display-r"}""")
        val problem = MemohError(event.code, event.args, fault = event.fault, requestId = event.requestId)
        assertEquals("缺少 desktop。", problem.text())
        assertEquals("display-r", problem.requestId)
    }
    @Test fun upstreamDiagnosticsAreSeparateFromTheEmptyResponseSummary() {
        val frame = Json.decodeFromString<UIStreamEvent>(
            """{"type":"error","code":"agent.empty_response","args":{"upstream":"  missing content  "}}""")
        val history = Json.decodeFromString<UIMessage>(
            """{"type":"error","id":1,"code":"agent.empty_response","args":{"upstream":"missing content"}}""")
        for (problem in listOf(frame.problem, history.problem)) {
            assertEquals("模型返回了空回复，请重试。", problem.text())
            assertEquals("missing content", problem.upstreamDetail)
        }
        assertNull(MemohError.parse("""{"code":"internal","detail":"server text"}""").upstreamDetail)
        assertNull(MemohError.parse("""{"code":"internal","args":{"upstream":42}}""").upstreamDetail)
    }
    @Test fun knownErrorsSupplySpecificSetupActions() {
        assertEquals(ErrorAction.BotSettings, MemohError("agent.chat_model_not_configured").action)
        assertEquals(ErrorAction.Agents, MemohError("external_runtime.auth_required").action)
        assertTrue(errorMessage("external_runtime.busy", status = 409).contains("上下文仍保留"))
        assertTrue(errorMessage("connector_oauth_client_not_configured").contains("OAuth App"))
        assertEquals(ErrorAction.Connectors, MemohError("connector.oauth_client_not_configured").action)
        assertTrue(errorMessage("schedule.model_required").contains("模型"))
        assertTrue(errorMessage("mcp.name_taken").contains("同名"))
    }
}
