package com.bluedragonmc.server.module

import com.bluedragonmc.server.Game
import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.utils.GameState
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import java.time.Duration

class GameStateModule(private val game: Game) : GameModule() {

    override var state: GameState
        get() = game.state
        set(value) {
            game.state = value
        }

    fun startGame() = game.start()

    fun endGame(queueAllPlayers: Boolean = true) = game.endGame(queueAllPlayers)

    fun endGameLater(delay: Duration = Duration.ZERO) = game.endGameLater(delay)

    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {}
}
