package com.bluedragonmc.server.impl

import com.bluedragonmc.server.service.Maps
import net.hollowcube.polar.PolarDataConverter
import net.hollowcube.polar.PolarLoader
import net.hollowcube.polar.PolarWorld
import net.hollowcube.polar.PolarWriter
import net.kyori.adventure.key.Key
import net.minestom.server.instance.InstanceContainer
import net.minestom.server.instance.anvil.AnvilLoader
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.coroutines.executeAsync
import org.slf4j.LoggerFactory
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths

private val client = OkHttpClient()

class PolarMapProvider : Maps.MapProvider<PolarLoader>() {

    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun provideMap(source: Maps.MapSource): PolarLoader {
        logger.info("Providing Polar map at ${source.url}")
        val request = Request.Builder().url(source.url).build()
        val response = client.newCall(request).executeAsync()
        val body = response.body
            ?: error("No response body while downloading map '${source.id}' from ${source.url}")
        logger.info("Got response of length ${body.contentLength()} (HTTP ${response.code})")

        if (response.code == 404 || (response.isSuccessful && body.contentLength() == 0L)) {
            logger.info("Map '${source.id}' has no contents yet. Providing an empty map with default values.")
            return PolarLoader(PolarWorld())
        }
        if (!response.isSuccessful) {
            error("Failed to download map '${source.id}' from ${source.url}: HTTP ${response.code}")
        }

        return try {
            PolarLoader(body.byteStream())
        } catch (e: Throwable) {
            throw java.io.IOException("Failed to parse map '${source.id}' downloaded from ${source.url}", e)
        }
    }

    override suspend fun serializeMap(instance: InstanceContainer): ByteArray = withContext(Dispatchers.IO) {
        val loader = instance.chunkLoader as PolarLoader
        instance.saveInstance().join() // update Polar's internal representation of the world (will not write any data to disk)
        PolarWriter.write(loader.world(), PolarDataConverter.NOOP)
    }

    override suspend fun uploadMap(source: Maps.MapSource, bytes: ByteArray) {
        val request = Request.Builder().url(source.url).method("POST", bytes.toRequestBody()).build()
        client.newCall(request).executeAsync()
    }
}

class AnvilMapProvider : Maps.MapProvider<AnvilLoader>() {

    private val logger = LoggerFactory.getLogger(this::class.java)

    @Suppress("DEPRECATION", "removal")
    override suspend fun provideMap(source: Maps.MapSource): AnvilLoader {
        logger.info("Providing Anvil map at ${source.url}")
        val path = Paths.get(URI.create(source.url))
        // Worlds created before 26.1 use the legacy `region/` layout and have no `dimensions/` directory.
        return if (Files.isDirectory(path.resolve("dimensions"))) {
            AnvilLoader(path, Key.key("minecraft", "overworld"))
        } else {
            AnvilLoader(path)
        }
    }

    override suspend fun serializeMap(instance: InstanceContainer): ByteArray {
        TODO("Anvil map saving is not implemented")
    }

    override suspend fun uploadMap(source: Maps.MapSource, bytes: ByteArray) {
        TODO("Anvil map saving is not implemented")
    }
}