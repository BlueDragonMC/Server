package com.bluedragonmc.server.game

import com.bluedragonmc.api.grpc.CommonTypes
import com.bluedragonmc.server.Game
import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.api.DatabaseConnectionStub
import com.bluedragonmc.server.api.OutgoingRPCHandlerStub
import com.bluedragonmc.server.event.CancellableGameEvent
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.service.Database
import com.bluedragonmc.server.service.Maps
import com.bluedragonmc.server.service.Messaging
import com.bluedragonmc.server.utils.cancelOn
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.timer.TaskSchedule
import net.minestom.testing.Env
import net.minestom.testing.EnvTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@EnvTest
class ScopedTaskTest {

    private class TestEvent(game: ModuleHolder) : CancellableGameEvent(game)

    private class CounterModule : GameModule() {
        var runs = 0

        override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
            buildTask { runs++ }.repeat(TaskSchedule.tick(1)).schedule()
        }
    }

    private class TestGame : Game(
        GameData(
            "test",
            Maps.MapSource("test", "test", CommonTypes.MapFormat.UNRECOGNIZED, ""),
            GameModeId.DEFAULT,
        )
    ) {
        val counter = CounterModule()

        override suspend fun initialize() {
            use(counter)
        }
    }

    @BeforeEach
    fun setup() {
        Messaging.initializeOutgoing(OutgoingRPCHandlerStub())
        Database.initialize(DatabaseConnectionStub())
    }

    @Test
    fun `Module tasks stop when the module is unregistered`(env: Env) {
        runBlocking {
            val game = TestGame()
            game.init()

            env.tick()
            env.tick()
            env.tick()
            assertTrue(game.counter.runs > 0, "The module's task should run while the module is registered")

            val runsBeforeUnregister = game.counter.runs
            game.unregister(game.counter)

            env.tick()
            env.tick()
            env.tick()
            assertEquals(
                runsBeforeUnregister,
                game.counter.runs,
                "The module's task should not run after the module is unregistered",
            )
        }
    }

    @Test
    fun `Game tasks stop when the game ends`(env: Env) {
        runBlocking {
            val game = TestGame()
            game.init()

            var runs = 0
            game.buildTask { runs++ }.repeat(TaskSchedule.tick(1)).schedule()

            env.tick()
            env.tick()
            assertTrue(runs > 0, "The game's task should run while the game is active")

            val runsBeforeEnd = runs
            game.endGame(queueAllPlayers = false)

            env.tick()
            env.tick()
            env.tick()
            assertEquals(runsBeforeEnd, runs, "The game's task should not run after the game ends")
        }
    }

    @Test
    fun `Tasks scheduled on a cancelled scope are cancelled immediately`(env: Env) {
        runBlocking {
            val game = TestGame()
            game.init()

            var runs = 0
            game.endGame(queueAllPlayers = false)

            // The TaskScope is cancelled when the game ends. Try to schedule a new task after the scope is cancelled:
            val task = game.counter.taskScope.scheduleNextTick { runs++ }

            env.tick()
            env.tick()

            assertFalse(task.isAlive, "A task scheduled on a cancelled scope should be cancelled")
            assertEquals(0, runs, "A task scheduled on a cancelled scope should never run")
        }
    }

    @Test
    fun `Module coroutines are cancelled when the module is unregistered`() {
        runBlocking {
            val game = TestGame()
            game.init()

            val job = game.counter.launch { awaitCancellation() }

            game.unregister(game.counter)

            val joined = runBlocking { withTimeoutOrNull(5.seconds) { job.join(); true } }
            assertEquals(true, joined, "The module's coroutine was not cancelled (timed out)")
            assertTrue(job.isCancelled, "The module's coroutine should be cancelled when the module is unregistered")
        }
    }

    @Test
    fun `Game coroutines are cancelled when the game ends`() {
        runBlocking {
            val game = TestGame()
            game.init()

            val job = game.launch { awaitCancellation() }

            game.endGame(queueAllPlayers = false)

            val joined = runBlocking { withTimeoutOrNull(5.seconds) { job.join(); true } }
            assertEquals(true, joined, "The game's coroutine was not cancelled (timed out)")
            assertTrue(job.isCancelled, "The game's coroutine should be cancelled when the game ends")
        }
    }

    @Test
    fun `cancelOn cancels the task when the event is triggered`(env: Env) {
        runBlocking {
            val game = TestGame()
            game.init()

            var runs = 0
            val task = game.buildTask { runs++ }
                .repeat(TaskSchedule.tick(1))
                .schedule()
                .cancelOn(game, TestEvent::class.java)

            env.tick()
            env.tick()
            assertTrue(runs > 0, "The task should run before the event is triggered")

            game.callEvent(TestEvent(game))

            assertFalse(task.isAlive(), "The task should be cancelled after the event is triggered")
        }
    }

    @Test
    fun `End-of-tick tasks run at the end of the current tick`(env: Env) {
        runBlocking {
            val game = TestGame()
            game.init()

            val order = mutableListOf<String>()
            // Start a task during the tick so both schedules are made from inside it
            game.buildTask {
                game.scheduleEndOfTick { order += "end" }
                game.scheduleNextTick { order += "next" }
            }.delay(TaskSchedule.immediate()).schedule()

            env.tick()
            assertEquals(listOf("end"), order, "The end-of-tick task should run in the current tick")

            env.tick()
            assertEquals(listOf("end", "next"), order, "The next-tick task should run at the start of the next tick")
        }
    }
}
