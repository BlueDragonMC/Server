package com.bluedragonmc.server

import net.kyori.adventure.text.Component
import java.util.concurrent.atomic.AtomicBoolean

/** The result of verifying whether a player is allowed to join a game before adding them. */
sealed interface JoinPreparation {
    /**
     * The player is allowed to join the [game] and a slot has been reserved for them. Call
     * [Game.addPlayerNow] on the tick thread to add them, or [Game.releaseJoin] if the join
     * is abandoned.
     */
    class Ready internal constructor(val game: Game) : JoinPreparation {
        private val slotReserved = AtomicBoolean(true)

        internal fun consumeSlot(): Boolean = slotReserved.compareAndSet(true, false)
    }

    /** The player is not allowed to join the game. */
    class Rejected internal constructor(val message: Component) : JoinPreparation
}
