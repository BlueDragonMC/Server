package com.bluedragonmc.server.impl

import com.bluedragonmc.server.service.Maps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.hollowcube.polar.PolarDataConverter
import net.hollowcube.polar.PolarLoader
import net.hollowcube.polar.PolarWorld
import net.hollowcube.polar.PolarWriter
import net.minestom.server.instance.InstanceContainer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.coroutines.executeAsync
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths

private val client = OkHttpClient()

class PolarMapProvider : Maps.MapProvider() {

    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun provideMap(source: Maps.MapSource): PolarLoader {
        logger.info("Providing Polar map at ${source.url}")
        if (source.url.startsWith("file:")) {
            val path = Paths.get(URI.create(source.url))
            if (!Files.isRegularFile(path)) {
                logger.info("Map '${source.id}' has no contents yet. Providing an empty map with default values.")
                return PolarLoader(PolarWorld()).setParallel(true)
            }
            return try {
                withContext(Dispatchers.IO) {
                    Files.newInputStream(path)
                }.use { PolarLoader(it).setParallel(true) }
            } catch (e: Throwable) {
                throw IOException("Failed to parse map '${source.id}' from ${source.url}", e)
            }
        }
        val request = Request.Builder().url(source.url).build()
        return client.newCall(request).executeAsync().use { response ->
            logger.info("Got response of length ${response.body.contentLength()} (HTTP ${response.code})")

            if (response.code == 404 || (response.isSuccessful && response.body.contentLength() == 0L)) {
                logger.info("Map '${source.id}' has no contents yet. Providing an empty map with default values.")
                return@use PolarLoader(PolarWorld()).setParallel(true)
            }
            if (!response.isSuccessful) {
                error("Failed to download map '${source.id}' from ${source.url}: HTTP ${response.code}")
            }

            try {
                PolarLoader(response.body.byteStream()).setParallel(true)
            } catch (e: Throwable) {
                throw IOException("Failed to parse map '${source.id}' downloaded from ${source.url}", e)
            }
        }
    }

    override suspend fun serializeMap(instance: InstanceContainer): ByteArray = withContext(Dispatchers.IO) {
        val loader = instance.chunkLoader as PolarLoader
        instance.saveInstance().join() // update Polar's internal representation of the world (will not write any data to disk)
        PolarWriter.write(loader.world(), PolarDataConverter.NOOP)
    }

    override suspend fun uploadMap(source: Maps.MapSource, bytes: ByteArray) {
        if (source.url.startsWith("file:")) {
            val path = Paths.get(URI.create(source.url))
            withContext(Dispatchers.IO) {
                path.parent?.let(Files::createDirectories)
                Files.write(path, bytes)
            }
            return
        }
        val request = Request.Builder().url(source.url).method("POST", bytes.toRequestBody()).build()
        client.newCall(request).executeAsync()
    }
}