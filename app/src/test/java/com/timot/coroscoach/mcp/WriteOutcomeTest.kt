package com.timot.coroscoach.mcp

import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.types.McpException
import io.modelcontextprotocol.kotlin.sdk.types.RPCError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Écriture COROS : refus certain (rien d'appliqué) ou issue inconnue (peut-être appliquée). */
class WriteOutcomeTest {
    @Test
    fun `requete jamais partie ou refusee avant traitement`() {
        assertTrue(CorosMcpClient.notApplied(UnknownHostException("mcpeu.coros.com")))
        assertTrue(CorosMcpClient.notApplied(StreamableHttpError(400, "Bad Request")))
        assertTrue(CorosMcpClient.notApplied(IllegalStateException("wrap", StreamableHttpError(429, "Too Many Requests"))))
        assertTrue(CorosMcpClient.notApplied(McpException(RPCError.ErrorCode.INVALID_PARAMS, "invalid params")))
    }

    @Test
    fun `delai depasse, coupure ou erreur serveur, issue inconnue`() {
        assertFalse(CorosMcpClient.notApplied(McpException(RPCError.ErrorCode.REQUEST_TIMEOUT, "Request timed out")))
        assertFalse(CorosMcpClient.notApplied(McpException(RPCError.ErrorCode.CONNECTION_CLOSED, "Connection closed")))
        assertFalse(CorosMcpClient.notApplied(McpException(RPCError.ErrorCode.INTERNAL_ERROR, "boom")))
        assertFalse(CorosMcpClient.notApplied(SocketTimeoutException("read timed out")))
        assertFalse(CorosMcpClient.notApplied(IOException("unexpected end of stream")))
        assertFalse(CorosMcpClient.notApplied(StreamableHttpError(502, "Bad Gateway")))
    }

    @Test
    fun `pause avant le nouvel essai d'une lecture, plus longue quand COROS est surcharge`() {
        repeat(20) {
            assertTrue(CorosMcpClient.defaultRetryDelayMs(IOException("coupure")) in 250L until 750L)
            assertTrue(CorosMcpClient.defaultRetryDelayMs(IllegalStateException("wrap", StreamableHttpError(429, "Too Many Requests"))) in 1_000L until 2_000L)
            assertTrue(CorosMcpClient.defaultRetryDelayMs(StreamableHttpError(503, "Service Unavailable")) in 1_000L until 2_000L)
            assertTrue(CorosMcpClient.defaultRetryDelayMs(StreamableHttpError(400, "Bad Request")) in 250L until 750L)
        }
    }
}
