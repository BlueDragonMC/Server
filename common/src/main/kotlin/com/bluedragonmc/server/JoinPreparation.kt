package com.bluedragonmc.server

import net.kyori.adventure.text.Component

/** The result of verifying whether a player is allowed to join a game before adding them. */
sealed interface JoinPreparation {
    /**
     * The player is allowed to join the [game]. Call
     * [Game.addPlayerNow] on the tick thread to add them.
     */
    class Ready internal constructor(val game: Game) : JoinPreparation

    /** The player is not allowed to join the game. */
    class Rejected internal constructor(val message: Component) : JoinPreparation
}
