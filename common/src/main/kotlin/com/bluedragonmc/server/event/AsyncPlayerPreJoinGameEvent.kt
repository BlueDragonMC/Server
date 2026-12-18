package com.bluedragonmc.server.event

import com.bluedragonmc.server.ModuleHolder
import net.kyori.adventure.text.Component
import net.minestom.server.entity.Player
import net.minestom.server.event.trait.AsyncEvent
import net.minestom.server.event.trait.PlayerEvent

/**
 * Called before a player joins a game.
 *
 * Cancel the event to prevent the player from joining.
 * Blocking while handling this event is allowed because
 * it's always called off the tick thread.
 */
class AsyncPlayerPreJoinGameEvent(
    private val player: Player,
    game: ModuleHolder,
) : CancellableGameEvent(game), PlayerEvent, AsyncEvent {

    override fun getPlayer(): Player = player

    /**
     * Message shown to the player when this event is cancelled.
     */
    var rejectionMessage: Component = Component.translatable("queue.error.join_rejected")
}
