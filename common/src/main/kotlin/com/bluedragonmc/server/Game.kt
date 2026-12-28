package com.bluedragonmc.server

import com.bluedragonmc.server.event.GameStartEvent
import com.bluedragonmc.server.game.GameData
import com.bluedragonmc.server.logging.GameContextLogger
import com.bluedragonmc.server.logging.LogContext
import com.bluedragonmc.server.module.*
import com.bluedragonmc.server.module.minigame.win.WinModule
import com.bluedragonmc.server.service.Messaging
import com.bluedragonmc.server.utils.GameState
import com.bluedragonmc.server.utils.TickDispatcher
import com.bluedragonmc.server.utils.uuidV7
import kotlinx.coroutines.*
import net.kyori.adventure.text.Component
import net.minestom.server.adventure.audience.PacketGroupingAudience
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventListener
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.PlayerDisconnectEvent
import net.minestom.server.instance.Instance
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer
import kotlin.reflect.jvm.jvmName

abstract class Game(val data: GameData) : ModuleHolder(), PacketGroupingAudience {

    internal val roster = PlayerManager(this)
    val players: List<Player> get() = roster.players

    private val logContext: Map<String, String> by lazy { LogContext.game(this) }

    protected val logger: Logger = GameContextLogger(LoggerFactory.getLogger(this::class.java)) { logContext }

    /**
     * A random identifier unique to this game.
     */
    val id = uuidV7().toString()

    /** A short version of the game ID to be shown to players */
    val shortId = id.takeLast(8)

    internal val recorder = GameRecorder(this)
    internal val instances = GameInstances(this)
    internal val events = GameEventBus(this)
    internal val lifecycle = GameLifecycle(this)

    override val rootEventNode: EventNode<Event> get() = events.node

    /**
     * Finds a loaded module of the given type.
     *
     * Unlike [GameModule.getModule], a game may look up any of its modules without declaring a dependency,
     * since the game is responsible for wiring its own modules together.
     */
    inline fun <reified T : GameModule> getModule(): T = requireModule(T::class)

    /**
     * Finds a loaded module of the given type, or returns `null` if it is not loaded.
     *
     * Unlike [GameModule.getModuleOrNull], a game may look up any of its modules without declaring a dependency,
     * since the game is responsible for wiring its own modules together.
     */
    inline fun <reified T : GameModule> getModuleOrNull(): T? = findModule(T::class)

    open val maxPlayers = 8

    var state: GameState
        get() = lifecycle.state
        set(value) {
            lifecycle.state = value
        }

    /**
     * Starts the game if it isn't already started.
     * @return whether the game started
     */
    fun start(): Boolean {
        if (state == GameState.INGAME || state == GameState.ENDING) return false
        state = GameState.INGAME
        if (state != GameState.INGAME) return false
        GameMetrics.recordGameStarted()
        callEvent(GameStartEvent(this))
        return true
    }

    fun ownsInstance(instance: Instance): Boolean {
        return instances.owns(instance)
    }

    protected suspend fun useMandatoryModules() {
        // These provider modules expose the game's capabilities to other modules.
        use(PlayerListModule { roster.players })
        use(GameStateModule(this))
        use(GameInfoModule(this))
        use(ScopedTabListModule())

        Messaging.outgoing.onGameCreated(this)
        handleEvent<PlayerDisconnectEvent> { event ->
            roster.remove(event.player)
        }
        onGameStart {
            recorder.recordStart()
        }
        handleEvent<WinModule.WinnerDeclaredEvent> { event ->
            recorder.recordWinner(event)
        }
    }

    protected suspend fun onGameStart(handler: Consumer<GameStartEvent>) = handleEvent(handler)

    protected suspend inline fun <reified T : Event> handleEvent(
        handler: Consumer<T>,
    ) = handleEvent(EventListener.of(T::class.java, handler))

    protected suspend fun <T : Event> handleEvent(handler: EventListener<out T>) {
        use(SingleEventModule(handler))
    }

    fun getOwnedInstances(): List<Instance> = instances.owned()

    fun getRequiredInstances(): List<Instance> = instances.required()

    /**
     * Returns an instance owned by this game.
     * If the game owns multiple instances, an error is thrown.
     */
    fun getInstance() = instances.single()

    private val isJoinable
        get() = state.canPlayersJoin

    fun removeDisconnectedPlayers() = roster.removeDisconnected()

    /**
     * Returns whether [player] is allowed to join the game and reserves a slot for them.
     * If this succeeds, call [addPlayerNow] to finish adding the player or [releaseJoin] to release the reservation.
     */
    suspend fun prepareJoin(player: Player): JoinPreparation {
        if (!roster.tryReserveSlot()) {
            return JoinPreparation.Rejected(Component.translatable("queue.error.game_full"))
        }

        val joinEvent = try {
            roster.checkJoin(player)
        } catch (e: Throwable) {
            roster.releaseReservedSlot()
            throw e
        }

        if (joinEvent.isCancelled) {
            roster.releaseReservedSlot()
            return JoinPreparation.Rejected(joinEvent.rejectionMessage)
        }
        return JoinPreparation.Ready(this)
    }

    /** Cancel a prepared player join. Call this when the player disconnects. */
    fun releaseJoin(preparation: JoinPreparation.Ready) {
        roster.releaseReservedSlot(preparation)
    }

    /** Adds [player] to the game. Must be called on the tick thread. */
    fun addPlayerNow(
        preparation: JoinPreparation.Ready,
        player: Player,
        sendPlayer: Boolean = true,
    ): CompletableFuture<Instance> = roster.add(preparation, player, sendPlayer)

    /** Adds [player] to the game and optionally sends them to the instance. */
    fun addPlayerAsync(player: Player, sendPlayer: Boolean = true): CompletableFuture<Instance> {
        val result = CompletableFuture<Instance>()
        TickDispatcher.launch {
            val preparation = try {
                prepareJoin(player)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                result.completeExceptionally(e)
                return@launch
            }

            when (preparation) {
                is JoinPreparation.Rejected -> {
                    player.kick(preparation.message)
                    result.completeExceptionally(CancellationException("Player was rejected by game join check"))
                }
                is JoinPreparation.Ready -> {
                    if (!player.isOnline) {
                        releaseJoin(preparation)
                        result.completeExceptionally(CancellationException("Player disconnected before joining game"))
                        return@launch
                    }
                    try {
                        addPlayerNow(preparation, player, sendPlayer).whenComplete { instance, throwable ->
                            if (throwable != null) {
                                result.completeExceptionally(throwable)
                            } else {
                                result.complete(instance)
                            }
                        }
                    } catch (e: Throwable) {
                        releaseJoin(preparation)
                        result.completeExceptionally(e)
                    }
                }
            }
        }
        return result
    }

    override fun getPlayers(): Collection<Player> = roster.players

    open fun endGame(queueAllPlayers: Boolean = true) = lifecycle.end(queueAllPlayers)

    open fun endGameLater(delay: Duration = Duration.ZERO) = lifecycle.endLater(delay)

    open fun isInactive(): Boolean = lifecycle.isInactive()

    suspend fun init() {
        coroutineScope {
            lifecycle.beginInitialization(requireNotNull(coroutineContext[Job]))
            try {
                // Initialize mandatory modules for core functionality, like game state updates
                useMandatoryModules()

                // Run the game's initialization code
                initialize()

                // Make sure all module dependencies are resolved
                checkUnmetDependencies()

                currentCoroutineContext().ensureActive()
                logger.debug("Initializing game with modules: {}", modules.map { it::class.simpleName ?: it::class.jvmName })

                // Let the queue system send players to the game
                GameRegistry.add(this@Game)
                state = GameState.WAITING

                // Allow the game to start receiving events
                events.attach()
                currentCoroutineContext().ensureActive()

                if (lifecycle.finishInitialization()) {
                    throw CancellationException("Game ended during initialization")
                }
            } catch (e: Throwable) {
                if (!lifecycle.isEndingOrEnded()) {
                    if (e is CancellationException) {
                        logger.warn("Game initialization was cancelled", e)
                    } else {
                        GameMetrics.recordInitializationFailure()
                        logger.error("Failed to initialize game {} ({})", id, data.name, e)
                    }
                }
                try {
                    lifecycle.abortInitialization()
                } catch (cleanup: Throwable) {
                    e.addSuppressed(cleanup)
                }
                throw e
            }
        }
    }

    protected abstract suspend fun initialize()

    override fun toString(): String {
        val modules = modules.joinToString { it::class.simpleName ?: it::class.jvmName }
        val players = players.joinToString { it.username }
        return "Game(id='$id', data=$data, modules=$modules, players=$players, maxPlayers=$maxPlayers, isJoinable=$isJoinable, state=$state)"
    }
}