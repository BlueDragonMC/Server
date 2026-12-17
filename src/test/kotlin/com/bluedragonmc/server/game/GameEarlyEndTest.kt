package com.bluedragonmc.server.game

import com.bluedragonmc.api.grpc.CommonTypes
import com.bluedragonmc.server.Game
import com.bluedragonmc.server.GameRegistry
import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.api.DatabaseConnectionStub
import com.bluedragonmc.server.api.OutgoingRPCHandlerStub
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.service.Database
import com.bluedragonmc.server.service.Maps
import com.bluedragonmc.server.service.Messaging
import com.bluedragonmc.server.utils.GameState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.testing.Env
import net.minestom.testing.EnvTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@EnvTest
class GameEarlyEndTest {

    private class TestModule : GameModule() {
        var initialized = false
        var deinitialized = false

        override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
            initialized = true
        }

        override fun deinitialize() {
            deinitialized = true
        }
    }

    private class SuspendingGame : Game(
        GameData(
            "test",
            Maps.MapSource("test", "test", CommonTypes.MapFormat.UNRECOGNIZED, ""),
            GameModeId.DEFAULT,
        )
    ) {
        val module = TestModule()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun initialize() {
            use(module)
            started.complete(Unit)
            release.await()
        }
    }

    @BeforeEach
    fun setup() {
        Messaging.initializeOutgoing(OutgoingRPCHandlerStub())
        Database.initialize(DatabaseConnectionStub())
    }

    @Test
    @Suppress("UNUSED_PARAMETER")
    fun `Ending a game during initialization cancels and tears it down`(env: Env) = runBlocking {
        val game = SuspendingGame()
        val result = async { runCatching { game.init() } }

        game.started.await()
        game.endGame(queueAllPlayers = false)
        val outcome = withTimeout(5.seconds) { result.await() }

        assertTrue(outcome.exceptionOrNull() is CancellationException, "Initialization should be cancelled")
        assertTrue(game.module.initialized, "The module should have initialized before the game ended")
        assertTrue(game.module.deinitialized, "The module should be deinitialized when the game ends")
        assertFalse(GameRegistry.games.any { it === game }, "An ended game must not stay in the registry")
        assertEquals(GameState.ENDING, game.state)
    }

    @Test
    @Suppress("UNUSED_PARAMETER")
    fun `Cancelling initialization cleans up the partially initialized game`(env: Env) = runBlocking {
        val game = SuspendingGame()
        val job = launch { game.init() }

        game.started.await()
        job.cancelAndJoin()

        assertTrue(game.module.deinitialized, "The module should be deinitialized when initialization is cancelled")
        assertFalse(GameRegistry.games.any { it === game }, "A cancelled game must not stay in the registry")
    }
}
