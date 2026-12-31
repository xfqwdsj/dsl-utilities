package top.ltfan.dslutilities.test

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class V3FeaturesTest {
    @Test
    fun `recursive generic map builds nested generic results`() {
        val result = buildOptionRules {
            value = "root"
            at("child") {
                value = "child"
                at("leaf") { value = "leaf" }
            }
            at("child") {
                at("sibling") { value = "sibling" }
            }
        }

        assertEquals("root", result.value)
        val (value, children) = result.children.getValue("child")
        assertEquals("child", value)
        assertEquals(setOf("leaf", "sibling"), children.keys)
        assertEquals("leaf", children.getValue("leaf").value)
        assertEquals("sibling", children.getValue("sibling").value)

        (val editedValue = value, val editedChildren = children) =
            result {
                this.value = "root updated"
                at("child") {
                    at("leaf") { this.value = "leaf updated" }
                    at("new") { this.value = "new" }
                }
            }
        assertEquals("root", result.value)
        assertEquals("leaf", result.children.getValue("child").children.getValue("leaf").value)
        assertEquals("root updated", editedValue)
        assertEquals(
            "leaf updated",
            editedChildren.getValue("child").children.getValue("leaf").value,
        )
        assertEquals("new", editedChildren.getValue("child").children.getValue("new").value)
    }

    @Test
    fun `enum variants generate functions and property shorthands with entry annotations`() {
        val host = VariantHostImpl()
        host.playClickEffect(0.25f)
        host.playQuickEffect
        host.playSlowRiseEffect(1f)

        assertEquals(
            listOf("Click:0.25", "QuickRise:0.5", "SlowRise:1.0"),
            host.log,
        )
        assertEquals(HapticKind.SlowRise, host.selected)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "applyPrimitiveDslVariants.kt" }
                .readText()
        assertTrue("@ApiMarker(level = 23)" in generated, generated)
        assertTrue("playQuickEffect" in generated, generated)
        assertFalse("playLegacyEffect" in generated, generated)
    }

    @Test
    fun `variant commands and fallback properties work inside DSL builders`() {
        val command = buildVariantCommand { quickRiseValue }
        val fallback = buildVariantFallback { quickFallback }
        val untouched = buildVariantFallback()

        assertEquals(HapticKind.QuickRise, command.chosen)
        assertEquals(HapticKind.QuickRise, fallback.fallback)
        assertEquals(null, untouched.fallback)
    }

    @Test
    fun `annotation carriers apply to generated builder result function and members`() {
        val result = buildAnnotatedControl { labelAlias = "annotated" }
        assertEquals("annotated", result.label)

        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "AnnotatedControlDslBuilder.kt" }
                .readText()
        assertTrue("public class AnnotatedControlDslBuilder" in generated, generated)
        assertTrue(generated.contains("@SimpleMarker"), generated)
        assertTrue(generated.contains("@ApiMarker(level = 23)"), generated)
        assertTrue(generated.contains("@ApiMarker(level = 26)"), generated)
        assertTrue(generated.contains("@ApiMarker(level = 27)"), generated)
        val resultOffset = generated.indexOf("public data class AnnotatedControl")
        val functionOffset = generated.indexOf("public inline fun buildAnnotatedControl")
        assertTrue(resultOffset in 0..<functionOffset, generated)
        assertTrue("value" in generated)
    }

    @Test
    fun `property and function aliases forward reads writes and calls in DSLs and at top level`() {
        val (text, number) =
            buildAliasFeature {
                headline = "from alias"
                assertEquals("from alias", text)
                assertEquals("from alias", headline)
                caption = "from caption"
                assertEquals("from caption", headline)
                assignValue(12)
            }

        assertEquals("from caption", text)
        assertEquals(12, number)
        assertEquals(6, incrementByOne(5))
        assertEquals(10, 5.doubleIt)
    }

    @Test
    fun `same-named build function and result type coexist`() {
        val built = SameNameEffect { value = "dsl" }
        val direct = SameNameEffect(value = "direct")

        assertEquals("dsl", built.value)
        assertEquals("direct", direct.value)
    }

    @Test
    fun `promoted child parameters use defaults and providers once`() {
        ChildDurationProvider.calls = 0
        val result = buildPatternEvents {
            continuous {
                intensity = 0.8f
            }
            continuous(duration = 15) {
                intensity = 0.4f
                duration = 20
            }
        }

        assertEquals(1, ChildDurationProvider.calls)
        assertEquals(listOf(60, 20), result.events.map { it.duration })
        assertEquals(listOf(0.8f, 0.4f), result.events.map { it.intensity })
    }

    @Test
    fun `list child functions can declare their own parent defaults`() {
        ChildDurationProvider.calls = 0
        val result = buildExplicitContinuous {
            addContinuous { duration = 20 }
            addContinuous(duration = 40) { intensity = 0.9f }
        }

        assertEquals(0, ChildDurationProvider.calls)
        assertEquals(listOf(20, 40), result.events.map { it.duration })
        assertEquals(listOf(null, 0.9f), result.events.map { it.intensity })
    }

    @Test
    fun `list additions and named list scopes cover element collection vararg and constructors`() {
        val result = buildKeyframeCollection {
            intensity(Keyframe(1, 0.1f))
            intensity(listOf(Keyframe(2, 0.2f), Keyframe(3, 0.3f)))
            intensity(Keyframe(4, 0.4f), Keyframe(5, 0.5f))
            intensity(time = 6, value = 0.6f)
            intensity {
                add(Keyframe(7, 0.7f))
                addAll(listOf(Keyframe(8, 0.8f)))
                addAll(Keyframe(9, 0.9f), Keyframe(10, 1f))
            }
        }

        assertEquals(
            listOf(
                Keyframe(1, 0.1f),
                Keyframe(2, 0.2f),
                Keyframe(3, 0.3f),
                Keyframe(4, 0.4f),
                Keyframe(5, 0.5f),
                Keyframe(6, 0.6f),
                Keyframe(7, 0.7f),
                Keyframe(8, 0.8f),
                Keyframe(9, 0.9f),
                Keyframe(10, 1f),
            ),
            result.intensity,
        )
    }

    @Test
    fun `infix operator list entries preserve context parameters and receivers`() {
        val result =
            context(LabelContext("ops")) {
                buildOperatorPoints {
                    OperatorOperand(1) + 2
                    OperatorOperand(3) plus 4
                }
            }

        assertEquals(
            listOf(
                OperatorPoint(OperatorOperand(1), 2),
                OperatorPoint(OperatorOperand(3), 4),
            ),
            result.points,
        )
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "OperatorPointsDslBuilder.kt" }
                .readText()
        assertTrue("context(label: LabelContext)" in generated, generated)
        assertTrue(
            "override infix operator fun OperatorOperand.plus(y: Int)" in generated,
            generated,
        )
    }

    @Test
    fun `property child blocks convert results and leave direct assignment available`() {
        val built = buildCurveHost { curve { gain = 0.75f } }
        val direct = buildCurveHost { curve = ManualCurve(0.2f) }

        assertEquals(0.75f, built.curve?.gain)
        assertEquals(0.2f, direct.curve?.gain)
    }

    @Test
    fun `map scopes support duplicate key strategies and direct entry functions`() {
        val (merged, replaced, summed, directMap) =
            buildCollectionFeatures {
                merged {
                    put("a", 1)
                    put("a", 2)
                    this["b"] = 5
                    this["b"] = 6
                }
                replaced {
                    put("x", 1)
                    put("x", 2)
                }
                putDirect("k", 2)
                summed {
                    put("s", MergeableInt(3))
                    put("s", MergeableInt(4))
                }
            }

        assertEquals(mapOf("a" to 3, "b" to 11), merged)
        assertEquals(mapOf("x" to 2), replaced)
        assertEquals(mapOf("k" to 2), directMap)
        assertEquals(mapOf("s" to MergeableInt(7)), summed)
        assertFailsWith<IllegalArgumentException> {
            buildCollectionFeatures {
                rejected {
                    put("x", 1)
                    put("x", 2)
                }
            }
        }
    }

    @Test
    fun `set scopes and entry functions cover add addAll vararg and removal`() {
        val (tags, positiveSet, letters) =
            buildCollectionFeatures {
                tags {
                    add("a")
                    addAll(listOf("b", "c"))
                    addAll("c", "d")
                    remove("b")
                }
                addLetter("x")
                addLetter("y")
                addLetter("x")
                positiveSet {
                    add(1)
                    add(2)
                    remove(1)
                }
            }

        assertEquals(setOf("a", "c", "d"), tags)
        assertEquals(setOf("x", "y"), letters)
        assertEquals(setOf(2), positiveSet)
    }

    @Test
    fun `map and set validators run at build time`() {
        val (validated, positiveSet) =
            buildCollectionFeatures {
                validated { put("good", 1) }
                positiveSet { add(1) }
            }
        assertEquals(mapOf("good" to 1), validated)
        assertEquals(setOf(1), positiveSet)

        assertFailsWith<IllegalArgumentException> {
            buildCollectionFeatures { validated { put(" ", 1) } }
        }
        assertFailsWith<IllegalArgumentException> {
            buildCollectionFeatures { validated { put("x", 0) } }
        }
        assertFailsWith<IllegalArgumentException> {
            buildCollectionFeatures { positiveSet { add(0) } }
        }
    }

    @Test
    fun `map child entries build results and converter-backed builder storage`() {
        val built = buildChildMap {
            child("a") { label = "one" }
            child("a") { label = "two" }
            child("b") { label = "bee" }
        }
        val converted = buildBuilderValueMap {
            raw("a") { label = "one" }
            raw("a") { label = "two" }
            raw("b") { label = "bee" }
        }

        assertEquals(mapOf("a" to "two", "b" to "bee"), built.entries.mapValues { it.value.label })
        assertEquals(
            mapOf("a" to ManualEntry("two"), "b" to ManualEntry("bee")),
            converted.rawEntries,
        )
    }

    @Test
    fun `existing results can come from inferred factories or constructors`() {
        val inferred = buildFactoryProduct(name = "item") { count = 4 }
        val external = buildExternalConfig { label = "configured" }

        assertEquals(FactoryProduct("item", 4), inferred)
        assertEquals(ExternalConfig(true, "configured"), external)
    }

    @Test
    fun `factory-derived builders support defaults copy edit and invoke`() {
        val original = derivedProduct("product") { count = 7 }
        val copied = original.toBuilder().apply { count = 8 }.build()
        val cleared = original.edit { note = null }
        val invoked = original { note = "invoked" }
        val same = original.edit {}

        assertEquals(DerivedProduct("product", 7, "default"), original)
        assertEquals(DerivedProduct("product", 8, "default"), copied)
        assertEquals(DerivedProduct("product", 7, null), cleared)
        assertEquals(DerivedProduct("product", 7, "invoked"), invoked)
        assertSame(original, same)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "DerivedProductBuilder.kt" }
                .readText()
        assertTrue("@FeatureDslMarker" in generated, generated)
        assertTrue("@SimpleMarker" in generated, generated)
        assertTrue("@ApiMarker(level = 23)" in generated, generated)
    }

    @Test
    fun `generated copy and edit isolate collections clear nulls and reuse equal results`() {
        val original = buildEditableStyle {
            color = "blue"
            overlay = "glow"
            tags.add("a")
            scores["x"] = 1
            flags.add("f")
        }
        val builder = original.toBuilder()
        builder.tags.add("b")
        builder.scores["y"] = 2
        builder.flags.add("g")
        val (tags, scores, flags) = builder.build()
        val (color, overlay) =
            original.edit {
                overlay = null
                color = "green"
            }
        val invoked = original { this.color = "purple" }
        val same = original.edit {}

        assertEquals(listOf("a"), original.tags)
        assertEquals(mapOf("x" to 1), original.scores)
        assertEquals(setOf("f"), original.flags)
        assertEquals(listOf("a", "b"), tags)
        assertEquals(mapOf("x" to 1, "y" to 2), scores)
        assertEquals(setOf("f", "g"), flags)
        assertNull(overlay)
        assertEquals("green", color)
        assertEquals("purple", invoked.color)
        assertSame(original, same)
    }

    @Test
    fun `mergeable classes apply fallback recursive custom and reuse strategies`() {
        val override =
            LayerMergeConfig(
                title = null,
                fixed = "override",
                nested = NestedMergeConfig(label = null, level = 2),
                joined = "A",
            )
        val fallback =
            LayerMergeConfig(
                title = "fallback",
                fixed = "fallback",
                nested = NestedMergeConfig(label = "nested fallback", level = 1),
                joined = "B",
            )
        val (title, fixed, nested, joined) = override.mergeWith(fallback)
        val reusable = ReusableMerge("base", 1)
        val customMethod = CustomMethodMerge(null).combine(CustomMethodMerge(4))

        assertEquals("fallback", title)
        assertEquals("override", fixed)
        assertEquals(NestedMergeConfig("nested fallback", 2), nested)
        assertEquals("A|B", joined)
        assertSame(reusable, reusable.mergeWith(reusable))
        assertEquals(4, customMethod.value)
        assertNotSame(customMethod, customMethod.combine(customMethod))
    }

    @Test
    fun `mergeable generated results merge properties with their configured strategies`() {
        val receiver = buildMergeableSpec {
            count = 1
        }
        val fallback = buildMergeableSpec {
            label = "fallback"
            count = 2
            tags.add("fallback")
        }
        val (label, count, tags) = receiver.mergeWith(fallback)

        assertEquals("fallback", label)
        assertEquals(1, count)
        assertEquals(emptyList(), tags)
        assertSame(receiver, receiver.mergeWith(receiver))
    }

    @Test
    fun `internal builder storage can back a public scope and public entry`() {
        val snapshot = panel {
            item("first")
            item("second")
        }

        assertEquals(listOf("first", "second"), snapshot.items.map { it.value })
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "HiddenPanelBuilder.kt" }
                .readText()
        assertTrue("internal class HiddenPanelBuilder" in generated, generated)
        assertTrue("public data class PanelSnapshot" in generated, generated)
        assertTrue("public fun panel(block: PanelScope.() -> Unit = {})" in generated, generated)
        assertTrue("inline fun panel" !in generated, generated)
    }

    @Test
    fun `generic list specification resolves its element type and result`() {
        val result = buildGenericList {
            items.add(1)
            items.add(2)
        }

        assertEquals(listOf(1, 2), result.items)
    }

    @Test
    fun `top-level build entries expose ordered promoted parameters and defaults`() {
        EntryDefaultsProvider.calls = 0
        val (provided, required) = buildEntryDefaults()
        assertEquals(1, EntryDefaultsProvider.calls)
        (val explicitProvided = provided, val explicitRequired = required) =
            buildEntryDefaults(3, 9)
        assertEquals(1, EntryDefaultsProvider.calls)
        EntryDefaultsProvider.calls = 0
        val direct = EntryDefaultsDslBuilder()
        assertEquals(1, EntryDefaultsProvider.calls)

        assertEquals(7, required)
        assertEquals(5, provided)
        assertEquals(3, explicitRequired)
        assertEquals(9, explicitProvided)
        assertEquals(7, direct.required)
        assertEquals(5, direct.provided)
    }

    @Test
    fun `list child converters produce the declared element type`() {
        val result = buildConvertedList {
            curve { gain = 0.5f }
            curve { gain = 0.75f }
        }

        assertEquals(listOf(ManualCurve(0.5f), ManualCurve(0.75f)), result.curves)
    }

    @Test
    fun `map child entries can bind a named child key property`() {
        val result = buildKeyedChildMap {
            keyed("first") { label = "one" }
            keyed("second") { label = "two" }
        }

        assertEquals("one", result.entries.getValue("first").label)
        assertEquals("two", result.entries.getValue("second").label)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "KeyedChildMapDslBuilder.kt" }
                .readText()
        assertTrue("KeyedMapChildDslBuilder(key = key)" in generated, generated)
    }

    @Test
    fun `generated builder and collection scopes carry the configured DSL marker`() {
        val (value, items, entries, flags) =
            buildMarkedScope {
                value = "scoped"
                items { add("a") }
                entries { put("k", 1) }
                flags { add("f") }
            }

        assertEquals("scoped", value)
        assertEquals(listOf("a"), items)
        assertEquals(mapOf("k" to 1), entries)
        assertEquals(setOf("f"), flags)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "MarkedScopeDslBuilder.kt" }
                .readText()
        assertEquals(4, Regex("@FeatureDslMarker").findAll(generated).count(), generated)
    }

    @Test
    fun `variant shorthand properties preserve getter-only annotations`() {
        val host = GetterVariantHostImpl()
        host.basicApi
        host.specialApi

        assertEquals(listOf(GetterVariantKind.Basic, GetterVariantKind.Special), host.log)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "applyGetterVariantDslVariants.kt" }
                .readText()
        assertTrue("@GetterApi" in generated, generated)
    }

    @Test
    fun `generic child scopes and list entries specialize their type arguments`() {
        val host = buildGenericHost { typed { value = 3 } }
        val listed = buildGenericChildListHost {
            child { value = 4 }
            child { value = 5 }
        }

        assertEquals(3, host.typed.value)
        assertEquals(listOf(4, 5), listed.children.map { it.value })
    }

    @Test
    fun `external results support copy edit and invoke`() {
        val original = buildExternalConfig { label = "one" }
        val copied = original.toBuilder().apply { label = "two" }.build()
        val edited = original.edit { enabled = false }
        val invoked = original { label = "three" }
        val same = original.edit {}

        assertEquals(ExternalConfig(true, "one"), original)
        assertEquals(ExternalConfig(true, "two"), copied)
        assertEquals(ExternalConfig(false, "one"), edited)
        assertEquals(ExternalConfig(true, "three"), invoked)
        assertSame(original, same)
    }

    @Test
    fun `element factories can be object functions`() {
        val result = buildFactoryPointList {
            point("a")
            point("b")
        }

        assertEquals(listOf(FactoryPoint("a"), FactoryPoint("b")), result.points)
    }

    @Test
    fun `property child DSL infers the child specification from the property type`() {
        val result = buildInferredCurveHost { curve { gain = 0.9f } }

        assertEquals(0.9f, result.curve?.gain)
    }

    @Test
    fun `map children arrays and converters produce converted entries`() {
        val result = buildMultiChildMap {
            alpha("a") { label = "alpha" }
            beta("b") { label = "beta" }
        }

        assertEquals(mapOf("a" to ManualEntry("alpha"), "b" to ManualEntry("beta")), result.entries)
    }

    @Test
    fun `map scopes provide collection-wide putAll remove and clear helpers`() {
        val result = buildCollectionFeatures {
            scopeOps {
                putAll(mapOf("a" to 1, "b" to 2))
                remove("a")
                putAll(mapOf("c" to 3, "d" to 4))
                clear()
                this["final"] = 5
            }
        }

        assertEquals(mapOf("final" to 5), result.scopeOps)
    }

    @Test
    fun `recursive merge honors a nested mergeable method name`() {
        val receiver = CustomRecursiveMerge(CustomNestedMerge(null, 1))
        val fallback = CustomRecursiveMerge(CustomNestedMerge("fallback", 2))
        val merged = receiver.mergeWith(fallback)

        assertEquals(CustomNestedMerge("fallback", 1), merged.nested)
        val generated =
            File("build/generated/ksp")
                .walkTopDown()
                .first { it.name == "CustomRecursiveMergeDslMerge.kt" }
                .readText()
        assertTrue(".combine(" in generated, generated)
    }
}
