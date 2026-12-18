package com.bluedragonmc.server.event

import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.utils.GameState

/**
 * Called after a game's state has changed.
 *
 * The game's state is already [newState] when this event is dispatched.
 *
 * Used to propagate state updates to external services, such as with the MessagingModule.
 */
class GameStateChangedEvent(game: ModuleHolder, val oldState: GameState, val newState: GameState) : GameEvent(game)
