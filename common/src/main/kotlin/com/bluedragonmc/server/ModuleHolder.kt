package com.bluedragonmc.server

import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.utils.TaskScheduler
import com.bluedragonmc.server.utils.TaskScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.minestom.server.event.Event
import net.minestom.server.event.EventFilter
import net.minestom.server.event.EventNode
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Predicate
import kotlin.reflect.KClass

open class ModuleHolder : TaskScheduler {

    override val taskScope = TaskScope("holder:${javaClass.simpleName}")

    private val logger = LoggerFactory.getLogger(ModuleHolder::class.java)

    /**
     * The root event node that every module's child node is attached to.
     *
     * Callers hosting modules outside of a [Game] should add this node as a child
     * of their own event node. Subclasses (such as [Game]) may override this to
     * supply a filtered or otherwise customized event node.
     */
    open val rootEventNode: EventNode<Event> by lazy {
        EventNode.all("module-holder")
    }

    private data class WaitingGameModule<T : GameModule>(
        val module: T,
        val filter: Predicate<Event>,
        val callback: suspend (T) -> Unit,
    ) {
        suspend fun addTo(holder: ModuleHolder) = holder.add(module, filter, callback)
    }

    /**
     * A list of modules that have been added with the [use] method, but their dependencies have not yet been registered.
     */
    private val waiting = mutableListOf<WaitingGameModule<*>>()

    /**
     * A list of modules that have been loaded and subscribed to an event node.
     */
    @PublishedApi
    internal val modules: MutableList<GameModule> = CopyOnWriteArrayList()

    /**
     * The simple names of every loaded module, in registration order.
     */
    fun getModuleNames(): List<String> = modules.map { it::class.simpleName.orEmpty() }

    /**
     * Unregisters the first loaded module whose simple class name matches [name].
     *
     * @return `true` if a module was found and unregistered.
     */
    fun unregisterModule(name: String): Boolean {
        val module = modules.firstOrNull { it::class.simpleName == name } ?: return false
        unregister(module)
        return true
    }

    private fun <T : GameModule> hasModule(type: KClass<T>): Boolean = modules.any { type.isInstance(it) }
    inline fun <reified T : GameModule> hasModule(): Boolean = modules.any { it is T }

    /**
     * Looks up a loaded module by type, without any dependency validation.
     *
     * Only this holder's own internals, [Game], and other trusted non-module callers should use this.
     * [GameModule]s must use their dependency-checked [GameModule.getModule]/[GameModule.getModuleOrNull].
     */
    @Suppress("UNCHECKED_CAST")
    @PublishedApi
    internal fun <T : GameModule> findModule(type: KClass<T>): T? =
        modules.firstOrNull { type.isInstance(it) } as T?

    @PublishedApi
    internal fun <T : GameModule> requireModule(type: KClass<T>): T =
        findModule(type) ?: error("No module found of type ${type.simpleName} on game $this.")

    open suspend fun <T : GameModule> register(module: T, filter: Predicate<Event>) {
        currentCoroutineContext().ensureActive()
        module.attach(this)
        val node = EventNode.event(module::class.simpleName.orEmpty(), EventFilter.ALL, filter)
        node.priority = module.eventPriority
        rootEventNode.addChild(node)
        module.eventNode = node
        try {
            module.initialize(this, node)
            currentCoroutineContext().ensureActive()
        } catch (e: Throwable) {
            try {
                module.deinitialize()
            } catch (cleanup: Throwable) {
                e.addSuppressed(cleanup)
            }
            try {
                module.cancelTasks()
            } catch (cleanup: Throwable) {
                e.addSuppressed(cleanup)
            }
            node.parent?.removeChild(node)
            throw e
        }
    }

    open fun unregister(module: GameModule) {
        logger.debug("Unregistering module {}", module)
        try {
            module.deinitialize()
        } finally {
            module.cancelTasks()
            modules.remove(module)
            val node = module.eventNode
            node.parent?.removeChild(node)
        }
    }

    /**
     * Cancels every task scheduled through this holder's [taskScope].
     */
    internal fun cancelTasks() = taskScope.cancelAll()

    /**
     * Dispatches [event] on this holder's root event node.
     */
    fun callEvent(event: Event) = rootEventNode.call(event)

    /**
     * Dispatches a cancellable [event], running [successCallback] if it was not cancelled.
     */
    fun callCancellable(event: Event, successCallback: Runnable) =
        rootEventNode.callCancellable(event, successCallback)

    private suspend fun <T : GameModule> add(
        module: T,
        filter: Predicate<Event> = Predicate { true },
        callback: suspend (T) -> Unit = { },
    ) {
        waiting.removeIf { it.module == module }

        // Before adding this dependency, add any of its soft dependencies (if present)
        val softDependencies = module.getSoftDependencies()
        val depsToRegister = waiting.filter { candidate ->
            softDependencies.any { dep -> dep.isInstance(candidate.module) }
        }
        for (softDependency in depsToRegister) {
            if (waiting.remove(softDependency)) {
                softDependency.addTo(this)
            }
        }

        logger.debug("Registering ${module::class.simpleName}")
        register(module, filter)
        modules.add(module)
        callback(module)

        // If registering this dependency allows others to register, process those now
        for (waitingModule in ArrayList(waiting)) {
            if (waiting.any { it.module == waitingModule.module } && dependenciesMet(waitingModule.module, true)) {
                logger.debug("${waitingModule.module::class.simpleName} is ready!")
                waiting.remove(waitingModule)
                waitingModule.addTo(this)
            }
        }
    }

    suspend fun <T : GameModule> use(
        module: T,
        filter: Predicate<Event> = Predicate { true },
        callback: suspend (T) -> Unit = { },
    ) {
        // Make sure this module isn't accidentally being added twice
        if (modules.contains(module)) {
            return
        }

        // Ensure this module doesn't depend on itself
        if (module.getDependencies().any { it.isInstance(module) })
            throw IllegalStateException("Tried to register module which depends on itself: $module")

        waiting.removeIf { it.module == module }
        if (dependenciesMet(module, true)) {
            add(module, filter, callback)
        } else {
            logger.debug("Waiting for dependencies of ${module::class.simpleName}")
            waiting.add(WaitingGameModule(module, filter, callback))
        }
    }

    suspend fun checkUnmetDependencies() {

        logger.debug("The following dependencies are still waiting: {}", waiting.map { it.module::class.simpleName })

        for (waitingModule in ArrayList(waiting)) {
            if (waiting.any { it.module == waitingModule.module } && dependenciesMet(waitingModule.module, includeSoftDeps = false)) {
                logger.debug("Adding ${waitingModule.module::class.simpleName} without its soft dependencies")
                waiting.remove(waitingModule)
                waitingModule.addTo(this)
            }
        }

        if (waiting.isNotEmpty()) {
            error("The following required game modules did not have their dependencies met: ${waiting.map { it.module::class.simpleName }}")
        }
    }

    private fun dependenciesMet(module: GameModule, includeSoftDeps: Boolean): Boolean {
        val depList = if (includeSoftDeps) module.getDependencies() else module.getRequiredDependencies()

        return depList.all { dep ->
            modules.any {
                dep.isInstance(it)
            }
        }
    }
}
