package com.bluedragonmc.server.event

import com.bluedragonmc.server.*
import com.bluedragonmc.server.utils.GameState

/**
 * Called when the game starts.
 *
 * The game's [GameState] is already [GameState.INGAME] when this event is dispatched.
 * This event cannot be canceled.
 */
class GameStartEvent(game: ModuleHolder) : GameEvent(game)