package com.halo.sleepchime

import com.halo.sleepchime.ai.*
import com.halo.sleepchime.ai.client.DeepSeekResponsesClient
import com.halo.sleepchime.ai.protocol.*
import com.halo.sleepchime.ai.tools.*
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

class HubFailureIsolationTest {
    @Test fun linkedConnectionTestUsesHubAndReturnsClassifiedFailure() = runBlocking {
        com.halo.skylark.sdk.HubClient.setFollowAi(false)
        val result=DeepSeekResponsesClient({""}).testConnection()
        assertFalse(result.ok);assertEquals(AiErrorKind.MISSING_API_KEY,result.error!!.kind)
        assertFalse(result.error!!.message.contains("云雀"))
    }
    @Test fun chatRetainsHistoryAndDoesNotExecuteToolsOnHubFailure() = runBlocking {
        com.halo.skylark.sdk.HubClient.setFollowAi(false)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val old=AiChatMessage(1,AiRole.ASSISTANT,"原有睡眠建议")
        val store=InMemoryAiChatSessionStore(AiSessionSnapshot(messages=listOf(old)))
        var executed=0
        val tools=object:AiToolExecutor {
            override val tools=emptyList<ToolDefinition>()
            override suspend fun execute(call:ToolCallRequest):ToolOutcome {executed++;return ToolOutcome.success("{}")} }
        val controller=AiChatController(client=DeepSeekResponsesClient({""}),toolExecutor=tools,
            configProvider={AiChatConfig()},sessionStore=store,scope=scope)
        try {
            controller.ensureLoaded();controller.send("看看今晚的安排")
            withTimeout(15000) {while(controller.state.value.error==null) delay(30)}
            val state=controller.state.value
            assertEquals(old,state.messages.first());assertEquals(AiErrorKind.MISSING_API_KEY,state.error!!.kind)
            assertTrue(state.canRetry);assertEquals(0,executed)
            assertEquals(old,store.current()!!.messages.first())
        } finally {scope.cancel()}
    }
}
