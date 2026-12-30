package com.bluedragonmc.server.impl

import com.bluedragonmc.api.RpcRetryPolicy
import com.bluedragonmc.api.grpc.*
import com.bluedragonmc.api.grpc.Map
import com.bluedragonmc.api.grpc.Queue
import com.bluedragonmc.server.Game
import com.bluedragonmc.server.GameRegistry
import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.api.OutgoingRPCHandler
import com.bluedragonmc.server.event.GameStateChangedEvent
import com.bluedragonmc.server.module.*
import com.bluedragonmc.server.module.instance.InstanceModule
import com.bluedragonmc.server.service.Messaging
import com.bluedragonmc.server.utils.GameState
import com.bluedragonmc.server.utils.listen
import com.bluedragonmc.server.utils.miniMessage
import io.grpc.ConnectivityState
import io.grpc.ManagedChannelBuilder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import net.minestom.server.MinecraftServer
import net.minestom.server.command.CommandSender
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.instance.AddEntityToInstanceEvent
import net.minestom.server.event.player.PlayerDisconnectEvent
import net.minestom.server.event.player.PlayerSpawnEvent
import java.time.Duration
import java.util.*
import java.util.concurrent.TimeUnit

class OutgoingRPCHandlerImpl(serverAddress: String, serverPort: Int) : OutgoingRPCHandler {

    private lateinit var serverName: String

    private val channel =
        ManagedChannelBuilder.forAddress(serverAddress, serverPort)
            .defaultLoadBalancingPolicy("round_robin")
            .usePlaintext()
            .defaultServiceConfig(RpcRetryPolicy.serviceConfig)
            .enableRetry()
            .build()

    init {
        Runtime.getRuntime().addShutdownHook(Thread(::close, "outgoing-rpc-shutdown"))
    }

    override fun close() {
        if (channel.isShutdown) return

        channel.shutdown()
        try {
            channel.awaitTermination(10, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    @DependsOn(InstanceModule::class, PlayerListModule::class, GameStateModule::class, GameInfoModule::class)
    class MessagingModule : GameModule() {

        private var initJob: Job? = null

        override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
            val gameId = id
            val gameType = data.gameType
            val initialState = rpcGameState()
            initJob = Messaging.IO.launch {
                Messaging.outgoing.initGame(gameId, gameType, initialState)
            }

            eventNode.listen<GameStateChangedEvent> { event ->
                val gameId = id
                val gameState = event.newState.toRpcGameState(players.size, getModule<GameInfoModule>().maxPlayers)
                Messaging.IO.launch {
                    Messaging.outgoing.updateGameState(gameId, gameState)
                }

                if (event.newState == GameState.ENDING) {
                    val playerIds = players.map { it.uuid }
                    MinecraftServer.getSchedulerManager().buildTask {
                        Messaging.IO.launch {
                            Messaging.outgoing.getMarathonLeaderboard(playerIds, true)
                        }
                    }.delay(Duration.ofSeconds(2)).schedule()
                }
            }

            eventNode.listen<AddEntityToInstanceEvent> { event ->
                val gameId = GameRegistry.findGame(event.instance.uuid)?.id ?: return@listen
                val player = event.entity as? Player ?: return@listen
                launch {
                    Messaging.outgoing.recordInstanceChange(player, gameId)
                }
            }

            eventNode.listen<PlayerSpawnEvent> { event ->
                scheduleEndOfTick {
                    val gameId = id
                    val gameState = rpcGameState()
                    launch {
                        Messaging.outgoing.updateGameState(gameId, gameState)
                    }
                }
            }

            eventNode.listen<PlayerDisconnectEvent> { event ->
                scheduleEndOfTick {
                    val gameId = id
                    val gameState = rpcGameState()
                    launch {
                        Messaging.outgoing.updateGameState(gameId, gameState)
                    }
                }
            }
        }

        private fun rpcGameState() =
            state.toRpcGameState(players.size, getModule<GameInfoModule>().maxPlayers)

        override fun deinitialize() {
            if (MinecraftServer.isStopping()) return

            val gameId = id
            val creationJob = initJob ?: return
            Messaging.IO.launch {
                creationJob.join() // Wait for the "game created" message to be received before sending
                Messaging.outgoing.notifyInstanceRemoved(gameId)
            }
        }
    }

    private val instanceSvcStub = InstanceServiceGrpcKt.InstanceServiceCoroutineStub(channel)
    private val gameStateSvcStub = GameStateServiceGrpcKt.GameStateServiceCoroutineStub(channel)
    private val privateMessageStub =
        VelocityMessageServiceGrpcKt.VelocityMessageServiceCoroutineStub(channel)
    private val playerTrackerStub = PlayerTrackerGrpcKt.PlayerTrackerCoroutineStub(channel)
    private val queueStub = QueueServiceGrpcKt.QueueServiceCoroutineStub(channel)
    private val mapStub = MapServiceGrpcKt.MapServiceCoroutineStub(channel)
    private val partyStub = PartyServiceGrpcKt.PartyServiceCoroutineStub(channel)
    private val jukeboxStub = JukeboxGrpcKt.JukeboxCoroutineStub(channel)

    override fun isConnected(): Boolean {
        if (channel.isShutdown || channel.isTerminated || !::serverName.isInitialized) return false
        return when (channel.getState(true)) {
            ConnectivityState.READY, ConnectivityState.IDLE, ConnectivityState.CONNECTING -> true
            ConnectivityState.TRANSIENT_FAILURE, ConnectivityState.SHUTDOWN, null -> false
        }
    }

    override suspend fun initGameServer(serverName: String) {
        instanceSvcStub.withDeadlineAfter(5, TimeUnit.SECONDS).initGameServer(
            ServerTracking.InitGameServerRequest.newBuilder()
                .setServerName(serverName)
                .build()
        )
        this.serverName = serverName
    }

    override suspend fun onGameCreated(game: Game) {
        game.use(MessagingModule())
    }

    override suspend fun initGame(id: String, gameType: CommonTypes.GameType, gameState: CommonTypes.GameState) {
        instanceSvcStub.withDeadlineAfter(5, TimeUnit.SECONDS).createInstance(
            ServerTracking.InstanceCreatedRequest.newBuilder()
                .setInstanceUuid(id)
                .setGameType(gameType)
                .setServerName(serverName)
                .setGameState(gameState)
                .build()
        )
    }

    override suspend fun updateGameState(id: String, gameState: CommonTypes.GameState) {
        gameStateSvcStub.withDeadlineAfter(5, TimeUnit.SECONDS).updateGameState(
            ServerTracking.GameStateUpdateRequest.newBuilder()
                .setServerName(serverName)
                .setInstanceUuid(id)
                .setGameState(gameState)
                .build()
        )
    }

    override suspend fun notifyInstanceRemoved(gameId: String) {
        instanceSvcStub.withDeadlineAfter(5, TimeUnit.SECONDS).removeInstance(
            ServerTracking.InstanceRemovedRequest.newBuilder()
                .setServerName(serverName)
                .setInstanceUuid(gameId)
                .build()
        )
    }

    override suspend fun recordInstanceChange(player: Player, newGame: String) {
        playerTrackerStub.withDeadlineAfter(5, TimeUnit.SECONDS).playerInstanceChange(
            PlayerTrackerOuterClass.PlayerInstanceChangeRequest.newBuilder()
                .setServerName(serverName)
                .setUuid(player.uuid.toString())
                .setInstanceId(newGame)
                .build()
        )
    }

    override suspend fun playerTransfer(player: Player, newGame: String?) {
        playerTrackerStub.withDeadlineAfter(5, TimeUnit.SECONDS).playerTransfer(
            PlayerTrackerOuterClass.PlayerTransferRequest.newBuilder()
                .setUuid(player.uuid.toString())
                .setNewServerName(serverName)
                .apply {
                    if (newGame != null) {
                        newInstance = newGame
                    }
                }
                .build()
        )
    }

    override suspend fun queryPlayer(username: String?, uuid: UUID?): PlayerTrackerOuterClass.QueryPlayerResponse {
        return playerTrackerStub.withDeadlineAfter(5, TimeUnit.SECONDS).queryPlayer(
            PlayerTrackerOuterClass.PlayerQueryRequest.newBuilder()
                .apply {
                    if (username != null) setUsername(username)
                    if (uuid != null) setUuid(uuid.toString())
                }
                .build()
        )
    }

    override suspend fun getAvailableMaps(
        gameName: String?,
        gameMode: String?,
        whitelist: List<UUID>?,
        quickJoinOnly: Boolean,
        officialOnly: Boolean,
    ): Map.MapList {
        val builder = Map.GetAvailableMapsRequest.newBuilder()
        if (gameName != null) builder.gameName = gameName
        if (gameMode != null) builder.gameMode = gameMode
        if (whitelist != null) builder.whitelist =
            Map.PlayerList.newBuilder().addAllPlayers(whitelist.map { it.toString() }).build()
        if (quickJoinOnly) builder.quickJoinOnly = true
        if (officialOnly) builder.officialOnly = true
        return mapStub.withDeadlineAfter(5, TimeUnit.SECONDS).getAvailableMaps(builder.build())
    }

    override suspend fun updateMapConfig(mapId: String, configJson: String) {
        mapStub.withDeadlineAfter(5, TimeUnit.SECONDS).updateMapConfig(
            Map.UpdateMapConfigRequest.newBuilder()
                .setMapId(mapId)
                .setConfigJson(configJson)
                .build()
        )
    }

    override suspend fun copyMapData(sourceMapId: String, targetMapId: String) {
        mapStub.withDeadlineAfter(30, TimeUnit.SECONDS).copyMapData(
            Map.CopyMapDataRequest.newBuilder()
                .setSourceMapId(sourceMapId)
                .setTargetMapId(targetMapId)
                .build()
        )
    }

    override suspend fun deleteMap(mapId: String) {
        mapStub.withDeadlineAfter(10, TimeUnit.SECONDS).deleteMap(
            Map.DeleteMapRequest.newBuilder()
                .setMapId(mapId)
                .build()
        )
    }

    override suspend fun addToQueue(player: Player, gameType: CommonTypes.GameType) {
        queueStub.withDeadlineAfter(5, TimeUnit.SECONDS).addToQueue(
            Queue.AddToQueueRequest.newBuilder()
                .setPlayerUuid(player.uuid.toString())
                .setGameType(gameType)
                .build()
        )
    }

    override suspend fun bulkAddToQueue(messages: List<Pair<Player, CommonTypes.GameType>>) {
        queueStub.withDeadlineAfter(5, TimeUnit.SECONDS).bulkAddToQueue(
            Queue.BulkAddToQueueRequest.newBuilder()
                .addAllRequests(messages.map { [player, gameType] ->
                    Queue.AddToQueueRequest.newBuilder()
                        .setPlayerUuid(player.uuid.toString())
                        .setGameType(gameType)
                        .build()
                }).build()
        )
    }

    override suspend fun removeFromQueue(player: Player) {
        queueStub.withDeadlineAfter(5, TimeUnit.SECONDS).removeFromQueue(
            Queue.RemoveFromQueueRequest.newBuilder()
                .setPlayerUuid(player.uuid.toString())
                .build()
        )
    }

    override suspend fun getDestination(player: UUID): String? {
        return queueStub.withDeadlineAfter(5, TimeUnit.SECONDS).getDestinationGame(
            Queue.GetDestinationRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .build()
        ).gameId
    }

    override suspend fun sendPrivateMessage(message: Component, sender: CommandSender, recipient: UUID) {
        privateMessageStub.withDeadlineAfter(5, TimeUnit.SECONDS).sendMessage(
            VelocityMessage.PrivateMessageRequest.newBuilder()
                .setMessage(miniMessage.serialize(message))
                .setRecipientUuid(recipient.toString())
                .setSenderUsername((sender as? Player)?.username ?: "[Console]")
                .setSenderUuid((sender as? Player)?.uuid?.toString() ?: UUID(0L, 0L).toString())
                .build()
        )
    }

    override suspend fun inviteToParty(partyOwner: UUID, invitee: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).inviteToParty(
            PartySvc.PartyInviteRequest.newBuilder()
                .setPlayerUuid(invitee.toString())
                .setPartyOwnerUuid(partyOwner.toString())
                .build()
        )
    }

    override suspend fun acceptPartyInvitation(partyOwner: UUID, invitee: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).acceptInvitation(
            PartySvc.PartyAcceptInviteRequest.newBuilder()
                .setPlayerUuid(invitee.toString())
                .setPartyOwnerUuid(partyOwner.toString())
                .build()
        )
    }

    override suspend fun kickFromParty(partyOwner: UUID, player: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).removeFromParty(
            PartySvc.PartyRemoveRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .setPartyOwnerUuid(partyOwner.toString())
                .build()
        )
    }

    override suspend fun leaveParty(player: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).leaveParty(
            PartySvc.PartyLeaveRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .build()
        )
    }

    override suspend fun partyChat(message: String, sender: Player) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).partyChat(
            PartySvc.PartyChatRequest.newBuilder()
                .setPlayerUuid(sender.uuid.toString())
                .setMessage(message)
                .build()
        )
    }

    override suspend fun warpParty(partyOwner: Player, gameId: String) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).warpParty(
            PartySvc.PartyWarpRequest.newBuilder()
                .setPartyOwnerUuid(partyOwner.uuid.toString())
                .setInstanceUuid(gameId)
                .setServerName(serverName)
                .build()
        )
    }

    override suspend fun transferParty(partyOwner: Player, newOwner: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).transferParty(
            PartySvc.PartyTransferRequest.newBuilder()
                .setPlayerUuid(partyOwner.uuid.toString())
                .setNewOwnerUuid(newOwner.toString())
                .build()
        )
    }

    override suspend fun listPartyMembers(member: UUID): PartySvc.PartyListResponse {
        return partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).partyList(
            PartySvc.PartyListRequest.newBuilder()
                .setPlayerUuid(member.toString())
                .build()
        )
    }

    override suspend fun startMarathon(player: UUID, durationMs: Int) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).startMarathon(
            PartySvc.StartMarathonRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .setDurationMs(durationMs)
                .build()
        )
    }

    override suspend fun endMarathon(player: UUID) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).stopMarathon(
            PartySvc.StopMarathonRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .build()
        )
    }

    override suspend fun getMarathonLeaderboard(players: Collection<UUID>, silent: Boolean) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).getMarathonLeaderboard(
            PartySvc.MarathonLeaderboardRequest.newBuilder()
                .addAllPlayerUuids(players.map { it.toString() })
                .setSilent(silent)
                .build()
        )
    }

    override suspend fun recordCoinAward(player: UUID, coins: Int, gameId: String) {
        partyStub.withDeadlineAfter(5, TimeUnit.SECONDS).recordCoinAward(
            PartySvc.RecordCoinAwardRequest.newBuilder()
                .setPlayerUuid(player.toString())
                .setCoins(coins)
                .setGameId(gameId)
                .build()
        )
    }

    override suspend fun getSongInfo(player: Player): JukeboxOuterClass.PlayerSongQueue {
        return jukeboxStub.withDeadlineAfter(5, TimeUnit.SECONDS).getSongQueue(getSongQueueRequest {
            playerUuid = player.uuid.toString()
        })
    }

    override suspend fun setSongInfo(
        player: Player,
        songQueue: JukeboxOuterClass.PlayerSongQueue
    ) {
        jukeboxStub.withDeadlineAfter(5, TimeUnit.SECONDS).setSongQueue(setSongQueueRequest {
            playerUuid = player.uuid.toString()
            queue = songQueue
        })
    }
}
