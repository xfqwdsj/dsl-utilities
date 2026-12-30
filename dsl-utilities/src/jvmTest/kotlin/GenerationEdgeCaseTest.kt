package top.ltfan.dslutilities.test

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GenerationEdgeCaseTest {
    @Test
    fun `private interface helpers do not affect generated members`() {
        assertEquals("ok", buildPrivateResultMembers(name = "ok").name)
        assertEquals(1, buildPrivateBuildHelper {}.value)
    }

    @OptIn(ExperimentalDslType::class)
    @Test
    fun `source opt-ins apply to generated files`() {
        val value = ExperimentalValue("ok")
        assertSame(value, buildClassOptIn(value).value)
        assertSame(value, buildFileOptIn(value).value)
        assertSame(value, buildPropertyOptIn(value).value)
    }

    @Test
    fun `escaped and reserved required names generate valid entry points`() {
        val (`when`, block, builder) =
            buildReservedNames(`when` = "now", block = "body", builder = "factory")

        assertEquals("now", `when`)
        assertEquals("body", block)
        assertEquals("factory", builder)
    }

    @Test
    fun `read-only result properties override covariantly`() {
        val result = buildCovariantResult(name = "name")

        assertEquals("name", result.name)
    }

    @Test
    fun `nullable result properties override nullable Any properties`() {
        val result = buildNullableStringValue(value = null)

        assertNull(result.value)
    }

    @Test
    fun `required block names do not collide with configuration lambdas`() {
        val list = buildBlockList {
            blockChild(block = "list")
        }
        val scope = buildBlockScopeHolder {
            child(block = "scope")
        }

        assertEquals("list", list.items.single().let { it as BlockChild }.block)
        assertEquals("scope", scope.child.block)
    }

    @Test
    fun `public lists can use internal child helpers internally`() {
        val result = buildPublicInternalChildList {
            internalListChild
        }

        assertEquals("internal", (result.items.single() as InternalListChild).value)
    }

    @Test
    fun `internal child result visibility propagates through helpers and parent results`() {
        val list = buildPublicInternalResultList {
            publicInternalResultChild
        }
        val scope = buildPublicInternalResultScope {
            child()
        }

        assertEquals("internal-result", (list.items.single() as InternalChildResult).value)
        assertEquals("internal-result", scope.child.value)
    }

    @Test
    fun `diamond inheritance selects the most specific property type`() {
        val result = buildDiamondProperty(value = "specific")

        assertEquals("specific", result.value)
    }

    @Test
    fun `list children with required nested scopes are configured explicitly`() {
        val result = buildRequiredNestedList {
            requiredNestedChild {
                event { intensity = 0.25f }
            }
        }

        val child = result.items.single() as RequiredNestedChild
        assertEquals(0.25f, child.event.intensity)
    }

    @Test
    fun `backing names avoid DSL properties and child scopes`() {
        val (name, nameField, itemsField, childField, items, child) =
            buildBackingNames {
                items.add("item")
                child { intensity = 0.5f }
            }

        assertEquals("name", name)
        assertEquals("field", nameField)
        assertEquals(listOf("item"), items)
        assertEquals("items", itemsField)
        assertEquals("child", childField)
        assertEquals(0.5f, child.intensity)
    }

    @Test
    fun `validator classes with default arguments or secondary constructors are callable`() {
        val (value, secondary) = buildConstructorValidator()

        assertEquals("valid", value)
        assertEquals("valid-secondary", secondary)
        assertFailsWith<IllegalArgumentException> {
            buildConstructorValidator { this.value = "invalid" }
        }
        assertFailsWith<IllegalArgumentException> {
            buildConstructorValidator { this.secondary = "other" }
        }
    }

    @Test
    fun `backing names avoid inherited concrete properties`() {
        val builder = ConcreteBackingDslBuilder()

        assertEquals("default", builder.nameField)
        assertEquals("name", builder.build().name)
    }

    @Test
    fun `escaped initial values survive the generated file`() {
        val builder =
            File("build/generated/ksp").walkTopDown().firstOrNull {
                it.name == "EscapedCharInitialDslBuilder.kt"
            }
        assertNotNull(builder, "EscapedCharInitialDslBuilder.kt was not generated")
        val content = builder.readText()
        val escapes =
            listOf(
                "'\\u0000'",
                "'\\u0008'",
                "'\\u007f'",
                "'\\u2028'",
                "'\\u2029'",
                "'\\ufeff'",
                "'\\ue000'",
                "'\\u0378'",
                "'\\ud800'",
            )
        for (escape in escapes) {
            assertTrue(content.contains(escape), content)
        }
        assertTrue(content.contains("\"lone \\ud800 surrogate\""), content)

        val (
            nul,
            backspace,
            delete,
            lineSeparator,
            paragraphSeparator,
            format,
            privateUse,
            unassigned,
            surrogate,
            text) =
            buildEscapedCharInitial {}
        assertEquals('\u0000', nul)
        assertEquals('\u0008', backspace)
        assertEquals('\u007f', delete)
        assertEquals('\u2028', lineSeparator)
        assertEquals('\u2029', paragraphSeparator)
        assertEquals('\ufeff', format)
        assertEquals('\ue000', privateUse)
        assertEquals('\u0378', unassigned)
        assertEquals('\uD800', surrogate)
        assertEquals("lone \uD800 surrogate", text)
    }

    @Test
    fun `floating point initial values keep their shortest literal`() {
        val builder =
            File("build/generated/ksp").walkTopDown().firstOrNull {
                it.name == "FloatingPointInitialDslBuilder.kt"
            }
        assertNotNull(builder, "FloatingPointInitialDslBuilder.kt was not generated")
        val text = builder.readText()
        assertTrue(text.contains("= 0.1f"), text)
        assertTrue(text.contains("= 1.0E30f"), text)

        val (ratio, huge, tiny) = buildFloatingPointInitial {}
        assertEquals(0.1f, ratio)
        assertEquals(1e30f, huge)
        assertEquals(1e-320, tiny)
    }

    @Test
    fun `surrogate messages are escaped in the generated literal`() {
        val builder =
            File("build/generated/ksp").walkTopDown().firstOrNull {
                it.name == "EscapedMessageDslBuilder.kt"
            }
        assertNotNull(builder, "EscapedMessageDslBuilder.kt was not generated")
        val text = builder.readText()
        assertTrue(text.contains("\"value \\ud800 message\""), text)
        assertTrue(text.contains("\"list \\ud800 message\""), text)

        val (value, items) = buildEscapedMessage(value = "ok") { items.add("ok") }
        assertEquals("ok", value)
        assertEquals(listOf("ok"), items)
    }

    @Test
    fun `inner classes of generic outer classes keep their enclosing type`() {
        val builder =
            File("build/generated/ksp").walkTopDown().firstOrNull {
                it.name == "GenericOuterInnerDslBuilder.kt"
            }
        assertNotNull(builder, "GenericOuterInnerDslBuilder.kt was not generated")
        val text = builder.readText()
        assertTrue(text.contains("GenericOuter<String>.GenericInner<Int>"), text)
        assertTrue(text.contains("LayeredOuter<String>.LayeredMiddle<Int>.LayeredLeaf<Long>"), text)
        assertTrue(text.contains("GappedOuter<String>.GappedMiddle.GappedLeaf<Long>"), text)

        val outer = GenericOuter<String>()
        val expectedInner = outer.GenericInner<Int>()
        val expectedLayered = LayeredOuter<String>().LayeredMiddle<Int>().LayeredLeaf<Long>()
        val expectedGapped = GappedOuter<String>().GappedMiddle().GappedLeaf<Long>()
        val (inner, layered, gapped) =
            buildGenericOuterInner(
                inner = expectedInner,
                layered = expectedLayered,
                gapped = expectedGapped,
            )
        assertSame(expectedInner, inner)
        assertSame(expectedLayered, layered)
        assertSame(expectedGapped, gapped)
    }

    @Test
    fun `a member named Long keeps the minimum value literal intact`() {
        val result = buildShadowedLongInitial {}

        assertEquals(Long.MIN_VALUE, result.Long)
    }

    @Test
    fun `a result supertype satisfies its component and Any members`() {
        val result = buildSatisfiableComponent(name = "value")

        assertEquals("value", result.component1())
        assertTrue(result.toString().isNotEmpty())
    }

    @Test
    fun `concrete member extensions of a supertype are inherited`() {
        val result = buildConcreteMemberExtension(name = "value")

        assertEquals("value", result.name)
        with(result) {
            assertEquals("label", "text".label)
            assertEquals("described", "text".describe())
        }
    }

    @Test
    fun `a concrete member extension in a specification is inherited`() {
        val result = buildSpecConcreteMemberExtension {
            value = 2
            assertEquals("label", "text".label)
        }

        assertEquals(2, result.value)
    }

    @Test
    fun `covariant component declarations keep the narrowest inherited type`() {
        val result = buildCovariantComponent(name = "value")

        assertEquals("value", result.component1())
    }

    @Test
    fun `a concrete component declaration is overridden covariantly`() {
        val result = buildConcreteComponent(name = "value")

        assertEquals("value", result.component1())
    }
}
