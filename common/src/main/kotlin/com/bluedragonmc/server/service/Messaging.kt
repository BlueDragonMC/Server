package com.bluedragonmc.server.service

import com.bluedragonmc.server.api.IncomingRPCHandler
import com.bluedragonmc.server.api.OutgoingRPCHandler
import com.bluedragonmc.server.utils.RpcErrors
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

object Messaging {

    private val logger = LoggerFactory.getLogger(Messaging::class.java)

    lateinit var outgoing: OutgoingRPCHandler
        private set

    lateinit var incoming: IncomingRPCHandler
        private set

    private val ioJob = SupervisorJob()

    fun initializeOutgoing(connection: OutgoingRPCHandler) {
        outgoing = connection
    }

    fun initializeIncoming(handler: IncomingRPCHandler) {
        incoming = handler
    }

    fun isConnected(): Boolean =
        Messaging::incoming.isInitialized && incoming.isConnected() && Messaging::outgoing.isInitialized && outgoing.isConnected()

    val IO = object : CoroutineScope {
        override val coroutineContext: CoroutineContext =
            Dispatchers.IO + ioJob + CoroutineName("Messaging IO") + RpcErrors.handler("Messaging IO", logger)
    }

    /**
     * Waits for pending messaging work to finish for up to 5 seconds,
     * then cancels remaining Messaging IO jobs.
     */
    fun shutdownIO() {
        runBlocking {
            val finished = withTimeoutOrNull(5.seconds) {
                while (true) {
                    val jobs = ioJob.children.toList()
                    if (jobs.isEmpty()) break
                    jobs.joinAll()
                }
                true
            }
            if (finished == null) {
                logger.warn("Timed out waiting for {} Messaging IO jobs; cancelling them", ioJob.children.count())
            }
            ioJob.cancel()
            withTimeoutOrNull(5.seconds) { ioJob.join() }
        }
    }

    /**
     * Closes the outgoing gRPC channel.
     */
    fun closeOutgoing() {
        if (Messaging::outgoing.isInitialized) {
            outgoing.close()
        }
    }
}
