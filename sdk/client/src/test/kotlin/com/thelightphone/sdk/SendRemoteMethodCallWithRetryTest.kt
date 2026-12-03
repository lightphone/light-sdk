package com.thelightphone.sdk

import com.thelightphone.sdk.shared.LightResult
import com.thelightphone.sdk.shared.LightServiceMethod
import kotlin.test.Test
import kotlin.test.assertEquals

class SendRemoteMethodCallWithRetryTest {
    private val method = LightServiceMethod.GetToken
    private val refused = LightResult.Error(LightResult.ErrorCode.NoPermission, "caller not verified")
    private val rejected = LightResult.Error(LightResult.ErrorCode.InvalidToken, "invalid token")
    private val answer = LightResult.Success(method.encodeResponse(LightServiceMethod.GetToken.Response("data")))

    private val requests = mutableListOf<String>()
    private var renewals = 0

    private fun send(token: LightResult<Unit>, responses: List<LightResult<String>>, renewal: LightResult<Unit>) =
        sendRemoteMethodCallWithRetry(
            method,
            Unit,
            token,
            request = { methodId, _ -> requests += methodId; responses[requests.size - 1] },
            renewToken = { renewals++; renewal },
        )

    @Test
    fun `a refused token is returned without sending the call`() {
        val result = send(refused, emptyList(), LightResult.Success(Unit))

        assertEquals(refused, result)
        assertEquals(emptyList(), requests)
        assertEquals(0, renewals)
    }

    @Test
    fun `a call with a token is sent once`() {
        val result = send(LightResult.Success(Unit), listOf(answer), LightResult.Success(Unit))

        assertEquals(LightResult.Success(LightServiceMethod.GetToken.Response("data")), result)
        assertEquals(1, requests.size)
        assertEquals(0, renewals)
    }

    @Test
    fun `a rejected token is renewed and the call retried once`() {
        val result = send(LightResult.Success(Unit), listOf(rejected, answer), LightResult.Success(Unit))

        assertEquals(LightResult.Success(LightServiceMethod.GetToken.Response("data")), result)
        assertEquals(2, requests.size)
        assertEquals(1, renewals)
    }

    @Test
    fun `a refused renewal is returned without retrying the call`() {
        val result = send(LightResult.Success(Unit), listOf(rejected), refused)

        assertEquals(refused, result)
        assertEquals(1, requests.size)
        assertEquals(1, renewals)
    }

    @Test
    fun `a second rejection is returned`() {
        val result = send(LightResult.Success(Unit), listOf(rejected, rejected), LightResult.Success(Unit))

        assertEquals(rejected, result)
        assertEquals(2, requests.size)
        assertEquals(1, renewals)
    }
}
