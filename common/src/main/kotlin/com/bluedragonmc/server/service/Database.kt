package com.bluedragonmc.server.service

import com.bluedragonmc.server.api.DatabaseConnection
import com.bluedragonmc.server.utils.RpcErrors
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

object Database {

    private val logger = LoggerFactory.getLogger(Database::class.java)

    lateinit var connection: DatabaseConnection
        private set

    fun initialize(connection: DatabaseConnection) {
        Database.connection = connection
    }

    fun closeConnection() {
        if (::connection.isInitialized) {
            connection.close()
        }
    }

    private val ioJob = SupervisorJob()

    val IO = object : CoroutineScope {
        override val coroutineContext: CoroutineContext =
            Dispatchers.IO + ioJob + CoroutineName("Database IO") +
                RpcErrors.handler("Database IO", logger)
    }

    /**
     * Waits for pending database work to finish for up to 5 seconds,
     * then cancels remaining Database IO jobs.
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
                logger.warn("Timed out waiting for {} Database IO jobs; cancelling them", ioJob.children.count())
            }
            ioJob.cancel()
            withTimeoutOrNull(5.seconds) { ioJob.join() }
        }
    }
}
