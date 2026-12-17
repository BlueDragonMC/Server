package com.bluedragonmc.server.module.map

import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.service.Database
import com.bluedragonmc.server.service.Maps
import com.bluedragonmc.server.utils.DeferredChunkLoader
import kotlinx.coroutines.async
import net.minestom.server.MinecraftServer
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.instance.InstanceUnregisterEvent
import net.minestom.server.instance.*
import net.minestom.server.registry.RegistryKey
import net.minestom.server.tag.Tag
import net.minestom.server.world.DimensionType
import java.util.concurrent.ConcurrentHashMap

/**
 * Supplies an [InstanceContainer] to the [com.bluedragonmc.server.module.instance.InstanceContainerModule].
 *
 * **Note**: By default, [lighting](https://wiki.minestom.net/world/chunk-management/lightloader) is enabled by setting the chunk supplier to the [LightingChunk] constructor.
 * To disable this, you can revert it back to [DynamicChunk] like so:
 * ```kotlin
 * use(MapProviderModule(mapSource)) { module ->
 *   module.getInstance().setChunkSupplier(::DynamicChunk)
 * }
 * ```
 * 
 * [See Documentation](https://developer.bluedragonmc.com/modules/mapprovidermodule/)
 */
class MapProviderModule(
    val mapSource: Maps.MapSource,
    private val dimensionType: RegistryKey<DimensionType> = DimensionType.OVERWORLD
) : GameModule() {
    lateinit var instanceContainer: InstanceContainer
        private set

    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        // If this world has already been loaded, use its existing InstanceContainer
        if (loadedMaps.containsKey(mapSource.id)) {
            instanceContainer = loadedMaps[mapSource.id]!!
            return
        }

        // If not, create a new InstanceContainer
        instanceContainer = MinecraftServer.getInstanceManager().createInstanceContainer(dimensionType)
        val source = mapSource
        instanceContainer.chunkLoader = ReadOnlyChunkLoader(DeferredChunkLoader(Database.IO.async {
            Maps.provideMap(source)
        }))
        instanceContainer.setChunkSupplier(::LightingChunk)
        instanceContainer.setTag(MAP_NAME_TAG, mapSource.id)

        loadedMaps[mapSource.id] = instanceContainer
    }

    companion object {
        val loadedMaps = ConcurrentHashMap<String, InstanceContainer>()
        val MAP_NAME_TAG = Tag.String("anvil_file_map_name")

        init {
            // If an InstanceContainer is unregistered, remove it from `loadedMaps` so it can be garbage collected
            MinecraftServer.getGlobalEventHandler().addListener(InstanceUnregisterEvent::class.java) { event ->
                loadedMaps.entries.removeIf { (_, instance) -> instance == event.instance }
            }
        }
    }
}

/**
 * Delegates chunk loading to [delegate], but does not write chunks back when they are unloaded.
 *
 * PolarLoader re-serializes the entire chunk when it is unloaded, which would otherwise run
 * unnecessary synchronous work on the tick thread when the instance is unregistered.
 */
private class ReadOnlyChunkLoader(private val delegate: ChunkLoader) : ChunkLoader {
    override fun loadInstance(instance: Instance) = delegate.loadInstance(instance)
    override fun loadChunk(instance: Instance?, chunkX: Int, chunkZ: Int): Chunk? =
        delegate.loadChunk(instance, chunkX, chunkZ)

    override fun saveInstance(instance: Instance) = delegate.saveInstance(instance)
    override fun saveChunk(chunk: Chunk) = delegate.saveChunk(chunk)
    override fun saveChunks(chunks: Collection<Chunk>) = delegate.saveChunks(chunks)

    override fun supportsParallelSaving(): Boolean = delegate.supportsParallelSaving()
    override fun supportsParallelLoading(): Boolean = delegate.supportsParallelLoading()

    override fun unloadChunk(chunk: Chunk) {
        // Intentionally empty
    }
}
