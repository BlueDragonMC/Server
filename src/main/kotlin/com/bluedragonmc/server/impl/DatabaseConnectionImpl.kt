package com.bluedragonmc.server.impl

import com.bluedragonmc.server.CustomPlayer
import com.bluedragonmc.server.api.DatabaseConnection
import com.bluedragonmc.server.api.Environment
import com.bluedragonmc.server.event.DataLoadedEvent
import com.bluedragonmc.server.logging.LogContext
import com.bluedragonmc.server.model.ChatLogDocument
import com.bluedragonmc.server.model.GameDocument
import com.bluedragonmc.server.model.PlayerDocument
import com.bluedragonmc.server.model.Punishment
import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import com.mongodb.kotlin.client.coroutine.MongoDatabase
import com.mongodb.kotlin.client.model.Filters.elemMatch
import com.mongodb.kotlin.client.model.Filters.eq
import com.mongodb.kotlin.client.model.path
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.minestom.server.MinecraftServer
import net.minestom.server.entity.Player
import org.slf4j.LoggerFactory
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.reflect.KMutableProperty

internal class DatabaseConnectionImpl(connectionString: String) : DatabaseConnection {

    private val logger = LoggerFactory.getLogger(this::class.java)

    private val clientDelegate = lazy {
        MongoClient.create(MongoClientSettings.builder()
            .applyConnectionString(ConnectionString(connectionString))
            .applyToSocketSettings { block ->
                block.connectTimeout(5, TimeUnit.SECONDS)
            }
            .applyToClusterSettings { block ->
                block.serverSelectionTimeout(5, TimeUnit.SECONDS)
            }
            .build())
    }

    private val client: MongoClient by clientDelegate

    override fun close() {
        if (clientDelegate.isInitialized()) {
            clientDelegate.value.close()
        }
    }

    private val database: MongoDatabase by lazy {
        client.getDatabase(Environment.dbName)
    }

    private fun getPlayersCollection(): MongoCollection<PlayerDocument> = database.getCollection("players")
    private fun getGamesCollection(): MongoCollection<GameDocument> = database.getCollection("games")
    private fun getChatLogsCollection(): MongoCollection<ChatLogDocument> = database.getCollection("chatLogs")

    override suspend fun getPlayerDocument(username: String): PlayerDocument? {
        MinecraftServer.getConnectionManager().getOnlinePlayerByUsername(username)?.let {
            return (it as CustomPlayer).data
        }
        return getPlayersCollection().find(PlayerDocument::usernameLower eq username.lowercase()).firstOrNull()
    }

    override suspend fun getPlayerDocument(uuid: UUID): PlayerDocument? {
        MinecraftServer.getConnectionManager().getOnlinePlayerByUuid(uuid)?.let {
            return (it as CustomPlayer).data
        }
        return getPlayersCollection().find(Filters.eq(PlayerDocument::uuid.path(), uuid.toString())).firstOrNull()
    }

    override suspend fun getPlayerDocument(player: Player): PlayerDocument {
        val col = getPlayersCollection()
        val foundDocument = col.find(Filters.eq("_id", player.uuid.toString())).firstOrNull()
        return if (foundDocument == null) {
            // Create a document if it doesn't exist
            val newDocument = PlayerDocument(uuid = player.uuid)
            col.insertOne(newDocument)
            newDocument
        } else {
            foundDocument
        }
    }

    override suspend fun loadDataDocument(player: CustomPlayer) {
        // Load players' data from the database when they spawn
        if (player.isDataInitialized()) return
        try {
            player.data = getPlayerDocument(player)

            if (player.username != player.data.username || player.data.username.isBlank()) {
                // Keep an up-to-date record of player usernames
                player.data.update(PlayerDocument::username, player.username)
                player.data.update(PlayerDocument::usernameLower, player.username.lowercase())
                LogContext.with(LogContext.player(player)) {
                    logger.info("Updated username for ${player.uuid}: ${player.data.username} -> ${player.username}")
                }
            }
            if (player.data.usernameLower != player.username.lowercase()) {
                player.data.update(PlayerDocument::usernameLower, player.username.lowercase())
            }
            player.data.update(PlayerDocument::lastJoinDate, System.currentTimeMillis())
            player.loadPermissionMetadata()
            MinecraftServer.getGlobalEventHandler().call(DataLoadedEvent(player))
            LogContext.with(LogContext.player(player)) {
                logger.info("Loaded player data for ${player.username}")
            }
        } catch (e: Throwable) {
            LogContext.with(LogContext.player(player)) {
                logger.error("Player data for ${player.username} failed to load.")
            }
            MinecraftServer.getExceptionManager().handleException(e)
            player.kick(
                Component.translatable(
                    "module.database.data_load_fail",
                    NamedTextColor.RED
                )
            )
        }
    }

    override suspend fun rankPlayersByStatistic(key: String, sortCriteria: String, limit: Int): List<PlayerDocument> {

        val sort = when (sortCriteria) {
            "ASC" -> Sorts.ascending("statistics.$key")
            "DESC" -> Sorts.descending("statistics.$key")
            else -> error("Invalid sort order; expected \"ASC\" or \"DESC\".")
        }

        return getPlayersCollection()
            .find(Filters.exists("statistics.$key"))
            .sort(sort)
            .limit(limit)
            .toList()
            .filter { it.statistics.containsKey(key) }
    }

    override suspend fun getPlayerForPunishmentId(id: String): PlayerDocument? {
        return getPlayersCollection()
            .find(PlayerDocument::punishments elemMatch Filters.regex(Punishment::id.path(), "^$id"))
            .firstOrNull()
    }

    override suspend fun <T> updatePlayer(playerUuid: String, field: KMutableProperty<T>, value: T) {
        getPlayersCollection().updateOne(Filters.eq("_id", playerUuid), Updates.set(field.path(), value))
    }

    override suspend fun logGame(game: GameDocument) {
        getGamesCollection().insertOne(game)
    }

    override suspend fun logChatMessage(chatLog: ChatLogDocument) {
        getChatLogsCollection().insertOne(chatLog)
    }
}
