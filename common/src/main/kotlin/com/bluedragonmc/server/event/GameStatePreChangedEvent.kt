package com.bluedragonmc.server.event

import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.utils.GameState

/** Called before a game's state changes. If the event is cancelled, the state won't be changed. */
class GameStatePreChangedEvent(game: ModuleHolder, val newState: GameState) : CancellableGameEvent(game)
