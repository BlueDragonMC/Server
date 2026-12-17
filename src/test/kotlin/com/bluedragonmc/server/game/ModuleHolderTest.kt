package com.bluedragonmc.server.game

import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.module.DependsOn
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.module.SoftDependsOn
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.spyk
import io.mockk.unmockkAll
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Test
import java.util.function.Predicate
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ModuleHolderTest {

    private lateinit var instance: ModuleHolder

    private class SimpleModuleHolder : ModuleHolder() {
        override suspend fun <T : GameModule> register(module: T, filter: Predicate<Event>) {}
    }

    private open class GameModuleStub : GameModule() {
        override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {}
    }

    private open class SimpleGameModule : GameModuleStub()

    @DependsOn(SimpleGameModule::class)
    private class SimpleDependent : GameModuleStub()

    @DependsOn(SimpleGameModule::class)
    private class OtherSimpleDependent : GameModuleStub()

    @SoftDependsOn(SimpleGameModule::class)
    private class SimpleSoftDependent : GameModuleStub()

    private open class NeverRegisteredModule : GameModuleStub()

    @SoftDependsOn(NeverRegisteredModule::class)
    private class WaitingSoftDependent : GameModuleStub()

    @SoftDependsOn(WaitingSoftDependent::class)
    private class DependentOnWaitingSoftDependent : GameModuleStub()

    @DependsOn(SimpleDependent::class)
    private class MultiLevelDependent : GameModuleStub()

    @DependsOn(SimpleDependent::class, OtherSimpleDependent::class)
    private class MultiDependencyModule : GameModuleStub()

    @DependsOn(SelfDependency::class)
    private class SelfDependency : GameModuleStub()

    @BeforeEach
    fun setup() {
        instance = spyk<SimpleModuleHolder>()
    }

    @Test
    fun `Module with no dependencies is registered`() {
        runBlocking {
            val module = SimpleGameModule()
            instance.use(module)
            assertContains(instance.getModuleNames(), module::class.simpleName)
            coVerify {
                instance.register(module, any())
            }
        }
    }

    @Test
    fun `Modules registered after dependencies`() {
        runBlocking {
            val module = SimpleGameModule()
            val dependent = SimpleDependent()

            instance.use(dependent)
            assertTrue(instance.getModuleNames().isEmpty())
            coVerify(inverse = true) {
                instance.register(dependent, any()) // Make sure the dependent module was not registered too early
            }
            instance.use(module)
            assertContentEquals(instance.getModuleNames(), listOf(module::class.simpleName, dependent::class.simpleName))
            coVerifyOrder {
                // Make sure the two modules were registered, and in the correct order
                instance.register(module, any())
                instance.register(dependent, any())
            }
        }
    }

    @Test
    fun `Modules registered after soft dependencies`() {
        runBlocking {
            val module = SimpleGameModule()
            val dependent = SimpleSoftDependent()

            instance.use(dependent)
            assertTrue(instance.getModuleNames().isEmpty())
            coVerify(inverse = true) {
                instance.register(dependent, any()) // Make sure the dependent module was not registered too early
            }
            instance.use(module)
            assertContentEquals(instance.getModuleNames(), listOf(module::class.simpleName, dependent::class.simpleName))
            coVerifyOrder {
                // Make sure the two modules were registered, and in the correct order
                instance.register(module, any())
                instance.register(dependent, any())
            }
        }
    }

    @Test
    fun `Modules registered even if soft dependencies are absent`() {
        runBlocking {
            val dependent = SimpleSoftDependent()

            instance.use(dependent)
            assertTrue(instance.getModuleNames().isEmpty())
            coVerify(inverse = true) {
                instance.register(dependent, any()) // Make sure the dependent module was not registered too early
            }
            instance.checkUnmetDependencies()
            assertContentEquals(instance.getModuleNames(), listOf(dependent::class.simpleName))
            coVerify {
                // Make sure the module was registered
                instance.register(dependent, any())
            }
        }
    }

    @Test
    fun `Checking unmet dependencies registers waiting soft dependencies first`() {
        runBlocking {
            val softDependent = WaitingSoftDependent()
            val dependent = DependentOnWaitingSoftDependent()

            // Both stay waiting: the soft dependency is missing for the first module,
            // and the second module's soft dependency has not been registered yet.
            instance.use(dependent)
            instance.use(softDependent)

            assertDoesNotThrow {
                instance.checkUnmetDependencies()
            }
            assertContentEquals(
                listOf(softDependent::class.simpleName, dependent::class.simpleName),
                instance.getModuleNames(),
            )
            coVerifyOrder {
                instance.register(softDependent, any())
                instance.register(dependent, any())
            }
        }
    }

    @Test
    fun `Unsatisfied dependencies throw`() {
        runBlocking {
            val module = SimpleGameModule()
            val dependent = SimpleDependent()

            instance.use(dependent)
            assertThrows<IllegalStateException> {
                instance.checkUnmetDependencies()
            }
            instance.use(module)
            assertDoesNotThrow {
                instance.checkUnmetDependencies()
            }
        }
    }

    @Test
    fun `Module registration order`() {
        runBlocking {
            val first = SimpleGameModule()
            val second = SimpleDependent()
            val third = MultiLevelDependent()

            // Use the modules in reverse order
            instance.use(third)
            instance.use(second)
            instance.use(first)

            coVerifyOrder {
                // Make sure all modules were registered after their dependencies
                instance.register(first, any())
                instance.register(second, any())
                instance.register(third, any())
            }
        }
    }

    @Test
    fun `Multiple module dependents`() {
        runBlocking {
            val module = SimpleGameModule()
            val dependent1 = SimpleDependent()
            val dependent2 = OtherSimpleDependent()

            // Use multiple modules dependent on the same module type
            instance.use(dependent1)
            instance.use(dependent2)
            instance.use(module)

            // Make sure they were initialized in the correct order
            coVerifyOrder {
                instance.register(module, any())
                instance.register(dependent1, any())
                instance.register(dependent2, any())
            }
        }
    }

    @Test
    fun `Multiple module dependencies`() {
        runBlocking {
            val root = SimpleGameModule()
            val dependent1 = SimpleDependent()
            val dependent2 = OtherSimpleDependent()
            val multiDependency = MultiDependencyModule()

            // Use multiple modules to create a complex dependency tree
            instance.use(root) // no dependencies
            instance.use(multiDependency) // depends on dependent1 and dependent2
            instance.use(dependent1) // depends on root
            instance.use(dependent2) // depends on root

            // Ensure multiDependency was registered last, after BOTH of its dependencies have been initialized
            coVerifyOrder {
                instance.register(root, any())
                instance.register(dependent1, any())
                instance.register(dependent2, any())
                instance.register(multiDependency, any())
            }
        }
    }

    @Test
    fun `Register module twice`() {
        runBlocking {
            val module = SimpleGameModule()

            instance.use(module)
            assertContentEquals(instance.getModuleNames(), listOf(module::class.simpleName))
            instance.use(module)
            assertContentEquals(instance.getModuleNames(), listOf(module::class.simpleName))
            assertEquals(1, instance.getModuleNames().size)
        }
    }

    @Test
    fun `Self-dependency throws`() {
        runBlocking {
            val module = SelfDependency()

            assertThrows<IllegalStateException> {
                instance.use(module)
            }
        }
    }

    @Test
    fun `hasModule reflects registered modules`() {
        runBlocking {
            val module = SimpleGameModule()

            assertFalse(instance.hasModule<SimpleGameModule>())

            instance.use(module)

            assertTrue(instance.hasModule<SimpleGameModule>())
        }
    }

    @AfterEach
    fun cleanup() {
        unmockkAll()
    }

}