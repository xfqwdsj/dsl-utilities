package top.ltfan.dslutilities.test

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import top.ltfan.dslutilities.DslBuilder
import top.ltfan.dslutilities.DslChild
import top.ltfan.dslutilities.DslList
import top.ltfan.dslutilities.DslValue

class LabelContext(val prefix: String)

typealias ContextLabel = context(LabelContext) (Int) -> String

typealias ChainedLabel = ContextLabel

interface ContextWrites<C> {
    @DslValue(resultName = "title")
    context(titleField: C)
    fun title(value: String?)

    @DslList(resultName = "items")
    context(_: C)
    fun append(value: Int)
}

@DslBuilder
interface ContextCommandsDsl : ContextWrites<LabelContext> {
    @DslChild
    context(childBuilder: LabelContext, childField: Int)
    fun child(block: NamedChildDsl.() -> Unit)

    val label: ChainedLabel
    val format: context(LabelContext) String.(Int) -> String
    val labels: List<context(LabelContext) (Int) -> String>
}

class ContextParameterTest {
    @Test
    fun `context inputs stay separate from values and receivers`() {
        val label: ContextLabel = { index -> contextOf<LabelContext>().prefix + index }
        val result =
            buildContextCommands(
                label = label,
                format = { index -> contextOf<LabelContext>().prefix + this + index },
                labels = listOf(label),
            ) {
                context(LabelContext("write"), 1) {
                    title("sample")
                    append(2)
                    child { value = 3 }
                }
            }
        assertEquals("sample", result.title)
        assertEquals(listOf(2), result.items)
        assertEquals(3, result.child.value)
        context(LabelContext("read")) {
            assertEquals("read3", result.label(3))
            val render = result.format
            assertEquals("read-4", "-".render(4))
            assertEquals("read5", result.labels.single()(5))
        }
    }

    @Test
    fun `build KDoc describes the checks emitted for each builder`() {
        fun source(name: String) =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "${name}DslBuilder.kt" }
                .readText()
        assertTrue("@throws kotlin.IllegalArgumentException" in source("ContextCommands"))
        assertTrue("@throws kotlin.IllegalStateException" in source("RequiredValues"))
        assertTrue("@throws" !in source("NamedChild"))
    }
}
