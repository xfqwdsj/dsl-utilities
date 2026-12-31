package top.ltfan.dslutilities.test

import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import top.ltfan.dslutilities.DslAlias
import top.ltfan.dslutilities.DslBuilder
import top.ltfan.dslutilities.DslFromFactory
import top.ltfan.dslutilities.DslMap
import top.ltfan.dslutilities.DslMapDuplicateStrategy
import top.ltfan.dslutilities.DslVariants

enum class Action {
    Run,
}

class ActionHost(var calls: Int = 0)

@DslVariants(prefix = "do")
@DslAlias("dispatch")
fun ActionHost.perform(
    action: Action,
    vararg values: Int,
    block: ActionHost.() -> Unit = { calls++ },
) {
    check(action == Action.Run)
    calls += values.sum()
    block()
}

@DslVariants(prefix = "async")
suspend fun ActionHost.awaitAction(action: Action): CoroutineContext {
    perform(action)
    return coroutineContext
}

@DslVariants(prefix = "contextual")
context(host: ActionHost)
fun ActionHost.record(action: Action) {
    host.perform(action)
    this.calls += 2
}

data class NamedInputs(val block: String, val builder: Int)

@DslFromFactory(generateCopy = true, editInvoke = true)
fun inputs(block: String, builder: Int): NamedInputs = NamedInputs(block, builder)

@DslBuilder
interface MergedEntriesDsl {
    @DslMap(scopeName = "entries", duplicateKey = DslMapDuplicateStrategy.Merge)
    var entries: MutableMap<String, CustomMethodMerge>

    @DslMap(resultName = "direct", duplicateKey = DslMapDuplicateStrategy.Merge)
    fun put(key: String, value: CustomMethodMerge)
}

@DslAlias("repeatAction")
@DslVariants(prefix = "repeat")
fun ActionHost.times(action: Action, times: Int = 2, block: ActionHost.() -> Unit = { calls++ }) {
    repeat(times) { perform(action, block = block) }
}

@DslVariants(prefix = "label")
@DslAlias("actionLabel")
fun label(action: Action, label: String): String = "${action.name}: $label"

class ForwardingTest {
    @Test
    fun `forwarders resolve source functions shadowed by parameters`() {
        assertEquals("Run: first", labelRun("first"))
        assertEquals("Run: second", actionLabel(Action.Run, "second"))
    }

    @Test
    fun `suspend variants forward the coroutine context`() {
        val host = ActionHost()
        var observed: CoroutineContext? = null
        host::asyncRun.startCoroutine(
            Continuation(EmptyCoroutineContext) { observed = it.getOrThrow() },
        )
        assertEquals(EmptyCoroutineContext, observed)
        assertEquals(1, host.calls)
    }

    @Test
    fun `trailing defaults are evaluated by the original function`() {
        val host = ActionHost()
        host.repeatRun()
        host.repeatAction(Action.Run, 3)
        assertEquals(5, host.calls)
    }

    @Test
    fun `forwarders delegate omitted callbacks and pass varargs`() {
        val host = ActionHost()
        host.doRun
        host.doRun(1, 2)
        host.dispatch(Action.Run, 3)
        assertEquals(9, host.calls)
        host.doRun { calls += 5 }
        host.dispatch(Action.Run) { calls += 6 }
        val receiver = ActionHost()
        context(host) { receiver.contextualRun() }
        assertEquals(2, receiver.calls)
        assertEquals(21, host.calls)
    }

    @Test
    fun `factory arguments can use generated local names`() {
        val initial = buildInputs("first", 1) { builder++ }
        assertEquals(NamedInputs("first", 2), initial)
        assertEquals(NamedInputs("next", 2), initial { block = "next" })
    }

    @Test
    fun `map scopes and entry functions use the configured merge method`() {
        val first = CustomMethodMerge(7)
        val second = CustomMethodMerge(null)
        val (entries, direct) =
            buildMergedEntries {
                entries {
                    put("key", first)
                    put("key", second)
                }
                put("key", first)
                put("key", second)
            }
        assertEquals(first, entries.getValue("key"))
        assertEquals(entries, direct)
    }
}
