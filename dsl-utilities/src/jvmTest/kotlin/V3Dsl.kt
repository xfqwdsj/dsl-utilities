package top.ltfan.dslutilities.test

import top.ltfan.dslutilities.DslAlias
import top.ltfan.dslutilities.DslAnnotationBundle
import top.ltfan.dslutilities.DslBuilder
import top.ltfan.dslutilities.DslChild
import top.ltfan.dslutilities.DslFactory
import top.ltfan.dslutilities.DslFromFactory
import top.ltfan.dslutilities.DslInitialProvider
import top.ltfan.dslutilities.DslList
import top.ltfan.dslutilities.DslListAddition
import top.ltfan.dslutilities.DslMap
import top.ltfan.dslutilities.DslMapDuplicateStrategy
import top.ltfan.dslutilities.DslMerge
import top.ltfan.dslutilities.DslMergeStrategy
import top.ltfan.dslutilities.DslMergeable
import top.ltfan.dslutilities.DslMerger
import top.ltfan.dslutilities.DslParameter
import top.ltfan.dslutilities.DslSet
import top.ltfan.dslutilities.DslUseAnnotations
import top.ltfan.dslutilities.DslValue
import top.ltfan.dslutilities.DslVariants
import top.ltfan.dslutilities.DslVisibility

@DslBuilder(generateCopy = true, editInvoke = true)
interface OptionRulesDsl<T> {
    @DslValue var value: T?

    @DslMap(
        child = OptionRulesDsl::class,
        scopeName = "rules",
        entryName = "at",
        duplicateKey = DslMapDuplicateStrategy.KeepExisting,
    )
    var children: MutableMap<String, OptionRulesDsl<T>>
}

@Target(
    AnnotationTarget.ANNOTATION_CLASS,
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.PROPERTY_GETTER,
)
@Retention(AnnotationRetention.BINARY)
annotation class ApiMarker(val level: Int)

@DslAnnotationBundle @ApiMarker(23) annotation class Api23

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class SimpleMarker

@DslAnnotationBundle @ApiMarker(26) annotation class Api26

enum class HapticKind {
    Click,
    @ApiMarker(23) QuickRise,
    SlowRise,
    Legacy,
}

interface VariantHost {
    var selected: HapticKind?
    val log: MutableList<String>
}

class VariantHostImpl : VariantHost {
    override var selected: HapticKind? = null
    override val log: MutableList<String> = mutableListOf()
}

@DslVariants(
    parameter = "kind",
    prefix = "play",
    suffix = "Effect",
    exclude = ["Legacy"],
    rename = ["QuickRise=quick"],
    defaults = ["strength = 0.5f"],
)
fun VariantHost.applyPrimitive(kind: HapticKind, strength: Float) {
    selected = kind
    log += "$kind:$strength"
}

@DslBuilder
interface VariantCommandDsl {
    @DslVariants(suffix = "Value") @DslValue(resultName = "chosen") fun select(kind: HapticKind?)
}

@DslBuilder
interface VariantFallbackDsl {
    @DslVariants(
        suffix = "Fallback",
        exclude = ["Legacy"],
        rename = ["QuickRise=quick"],
    )
    @DslValue
    var fallback: HapticKind?
}

@DslUseAnnotations(Api26::class)
@DslBuilder(
    builderAnnotations = [SimpleMarker::class],
    resultAnnotations = [Api26::class],
    functionAnnotations = [Api23::class],
)
interface AnnotatedControlDsl {
    @ApiMarker(27) @DslAlias("labelAlias") @DslValue(initial = "value") var label: String
}

@DslBuilder
interface AliasFeatureDsl {
    @DslAlias("caption") @DslAlias("headline") @DslValue(initial = "base") var text: String

    @DslAlias("putValue")
    @DslAlias("assignValue")
    @DslValue(resultName = "number")
    fun setNumber(number: Int?)
}

@DslAlias("incrementByOne") fun incrementValue(value: Int): Int = value + 1

@DslAlias("doubleIt")
val Int.doubledValue: Int
    get() = this * 2

@DslBuilder(resultName = "SameNameEffect", functionName = "SameNameEffect")
interface SameNameEffectDsl {
    @DslValue(initial = "default") var value: String
}

object ChildDurationProvider : DslInitialProvider<Int> {
    var calls = 0

    override fun provide(): Int {
        calls++
        return 60
    }
}

interface ChildEvent {
    val duration: Int
    val intensity: Float?
}

@DslBuilder(supertype = ChildEvent::class, elementName = "continuous")
interface ChildParamDsl {
    @DslParameter(order = 0) @DslValue(provider = ChildDurationProvider::class) var duration: Int

    @DslValue var intensity: Float?
}

@DslBuilder
interface PatternEventsDsl {
    @DslList(children = [ChildParamDsl::class]) var events: MutableList<ChildEvent>
}

@DslBuilder
interface ExplicitContinuousDsl {
    @DslList(resultName = "events", child = ChildParamDsl::class)
    fun addContinuous(duration: Int = 30, block: ChildParamDsl.() -> Unit = {})
}

data class Keyframe(val time: Int, val value: Float)

@DslBuilder
interface KeyframeCollectionDsl {
    @DslList(
        scopeName = "intensity",
        additions =
            [
                DslListAddition.Element,
                DslListAddition.Collection,
                DslListAddition.Vararg,
                DslListAddition.Constructor,
            ],
        additionName = "intensity",
    )
    var intensity: MutableList<Keyframe>
}

data class OperatorOperand(val value: Int)

data class OperatorPoint(val x: OperatorOperand, val y: Int)

@DslBuilder
interface OperatorPointsDsl {
    @DslList(
        resultName = "points",
        elementFactory = OperatorPoint::class,
        receiverParameter = "x",
    )
    context(label: LabelContext)
    infix operator fun OperatorOperand.plus(y: Int)
}

interface CurveValue {
    val gain: Float?
}

@DslBuilder(supertype = CurveValue::class, elementName = "curve")
interface CurveDsl {
    @DslValue var gain: Float?
}

data class ManualCurve(override val gain: Float?) : CurveValue

object CurveConverter : DslFactory<CurveValue, ManualCurve> {
    override fun create(source: CurveValue): ManualCurve = ManualCurve(source.gain)
}

@DslBuilder
interface CurveHostDsl {
    @DslValue
    @DslChild(child = CurveDsl::class, converter = CurveConverter::class)
    var curve: ManualCurve?
}

object SumMerger : DslMerger<Int> {
    override fun merge(override: Int, fallback: Int): Int = override + fallback
}

data class MergeableInt(val value: Int) {
    fun mergeWith(fallback: MergeableInt): MergeableInt = MergeableInt(value + fallback.value)
}

@DslBuilder
interface CollectionFeaturesDsl {
    @DslMap(
        scopeName = "merged",
        duplicateKey = DslMapDuplicateStrategy.Merge,
        merger = SumMerger::class,
    )
    var merged: MutableMap<String, Int>

    @DslMap(scopeName = "replaced") var replaced: MutableMap<String, Int>

    @DslMap(
        scopeName = "rejected",
        duplicateKey = DslMapDuplicateStrategy.Reject,
    )
    var rejected: MutableMap<String, Int>

    @DslMap(resultName = "directMap") fun putDirect(key: String, value: Int)

    @DslMap(
        scopeName = "validated",
        validator = PositiveIntValidator::class,
        keyValidator = NonBlankValidator::class,
        message = "Map entries must be valid.",
    )
    var validated: MutableMap<String, Int>

    @DslMap(
        scopeName = "summed",
        duplicateKey = DslMapDuplicateStrategy.Merge,
    )
    var summed: MutableMap<String, MergeableInt>

    @DslMap(scopeName = "scopeOps") var scopeOps: MutableMap<String, Int>

    @DslSet(scopeName = "tags") var tags: MutableSet<String>

    @DslSet(resultName = "letters") fun addLetter(letter: String)

    @DslSet(
        scopeName = "positiveSet",
        validator = PositiveIntValidator::class,
        message = "Set values must be positive.",
    )
    var positiveSet: MutableSet<Int>
}

interface MapChildValue {
    val label: String?
}

@DslBuilder(supertype = MapChildValue::class, elementName = "mapChild")
interface MapChildDsl {
    @DslValue var label: String?
}

data class ManualEntry(val label: String?)

object MapChildConverter : DslFactory<MapChildValue, ManualEntry> {
    override fun create(source: MapChildValue): ManualEntry = ManualEntry(source.label)
}

@DslBuilder
interface ChildMapDsl {
    @DslMap(
        scopeName = "entries",
        entryName = "child",
        child = MapChildDsl::class,
    )
    var entries: MutableMap<String, MapChildValue>
}

@DslBuilder
interface BuilderValueMapDsl {
    @DslMap(
        scopeName = "rawEntries",
        entryName = "raw",
        child = MapChildDsl::class,
        converter = MapChildConverter::class,
    )
    var rawEntries: MutableMap<String, MapChildDsl>
}

data class FactoryProduct(val name: String, val count: Int)

object ProductFactory : DslFactory<FactoryProductDsl, FactoryProduct> {
    override fun create(source: FactoryProductDsl): FactoryProduct =
        FactoryProduct(source.name, source.count)
}

@DslBuilder(generateResult = false, factory = ProductFactory::class)
interface FactoryProductDsl {
    val name: String

    @DslValue(initial = "1") var count: Int
}

data class ExternalConfig(val enabled: Boolean, val label: String?)

@DslBuilder(
    generateResult = false,
    resultType = ExternalConfig::class,
    generateCopy = true,
    editInvoke = true,
)
interface ExternalConfigDsl {
    @DslValue(initial = "true") var enabled: Boolean
    @DslValue var label: String?
}

data class DerivedProduct(val name: String, val count: Int, val note: String?)

@Suppress("MayBeConstant", "RedundantNullableReturnType")
object DerivedProductDefaults {
    val count: Int = 5
    val note: String? = "default"
}

@DslFromFactory(
    builderName = "DerivedProductBuilder",
    functionName = "derivedProduct",
    defaults = DerivedProductDefaults::class,
    generateCopy = true,
    editInvoke = true,
    marker = FeatureDslMarker::class,
    builderAnnotations = [SimpleMarker::class],
    functionAnnotations = [Api23::class],
)
fun createDerivedProduct(
    name: String,
    count: Int = 5,
    note: String? = "default",
): DerivedProduct = DerivedProduct(name, count, note)

@DslBuilder(
    resultName = "EditableStyle",
    generateCopy = true,
    editInvoke = true,
)
interface EditableStyleDsl {
    @DslValue(initial = "red") var color: String
    @DslValue var overlay: String?
    @DslList var tags: MutableList<String>
    @DslMap var scores: MutableMap<String, Int>
    @DslSet var flags: MutableSet<String>
}

object JoinMerger : DslMerger<String> {
    override fun merge(override: String, fallback: String): String = "$override|$fallback"
}

@DslMergeable
data class NestedMergeConfig(
    val label: String?,
    val level: Int?,
)

@DslMergeable
data class LayerMergeConfig(
    val title: String?,
    val fixed: String,
    @DslMerge(strategy = DslMergeStrategy.Recursive) val nested: NestedMergeConfig?,
    @DslMerge(strategy = DslMergeStrategy.Custom, merger = JoinMerger::class) val joined: String,
)

@DslMergeable data class ReusableMerge(val name: String?, val count: Int)

@DslMergeable(methodName = "combine", reuseEqual = false)
data class CustomMethodMerge(val value: Int?)

@DslMergeable
@DslBuilder
interface MergeableSpecDsl {
    @DslValue var label: String?
    @DslValue(initial = "1") var count: Int
    @DslList var tags: MutableList<String>
}

interface PanelScope {
    @DslList(resultName = "items", elementFactory = PanelItem::class) fun item(value: String)
}

data class PanelItem(val value: String)

@DslBuilder(
    scope = PanelScope::class,
    builderName = "HiddenPanelBuilder",
    resultName = "PanelSnapshot",
    functionName = "panel",
    builderVisibility = DslVisibility.Internal,
    resultVisibility = DslVisibility.Public,
    functionVisibility = DslVisibility.Public,
)
internal interface HiddenPanelSpec : PanelScope

@DslBuilder
interface GenericListDsl<T> {
    @DslList var items: MutableList<T>
}

object EntryDefaultsProvider : DslInitialProvider<Int> {
    var calls = 0

    override fun provide(): Int {
        calls++
        return 5
    }
}

@DslBuilder
interface EntryDefaultsDsl {
    @DslParameter(order = 1, provider = EntryDefaultsProvider::class) val provided: Int

    @DslParameter(order = 0, name = "requiredValue", initial = "7") val required: Int

    @DslValue(initial = "x") var label: String
}

@DslBuilder
interface ConvertedListDsl {
    @DslList(
        children = [CurveDsl::class],
        converters = [CurveConverter::class],
    )
    var curves: MutableList<ManualCurve>
}

@DslBuilder(supertype = MapChildValue::class)
interface KeyedMapChildDsl {
    val key: String
    @DslValue var label: String?
}

@DslBuilder
interface KeyedChildMapDsl {
    @DslMap(
        scopeName = "entries",
        entryName = "keyed",
        child = KeyedMapChildDsl::class,
        keyProperty = "key",
    )
    var entries: MutableMap<String, MapChildValue>
}

@DslMarker annotation class FeatureDslMarker

@DslBuilder(marker = FeatureDslMarker::class)
interface MarkedScopeDsl {
    @DslValue var value: String?
    @DslList(scopeName = "items") var items: MutableList<String>
    @DslMap(scopeName = "entries") var entries: MutableMap<String, Int>
    @DslSet(scopeName = "flags") var flags: MutableSet<String>
}

@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.PROPERTY_GETTER,
)
@Retention(AnnotationRetention.BINARY)
annotation class GetterApi

enum class GetterVariantKind {
    Basic,
    @GetterApi Special,
}

interface GetterVariantHost {
    var value: GetterVariantKind?
    val log: MutableList<GetterVariantKind>
}

class GetterVariantHostImpl : GetterVariantHost {
    override var value: GetterVariantKind? = null
    override val log: MutableList<GetterVariantKind> = mutableListOf()
}

@DslVariants(suffix = "Api")
fun GetterVariantHost.applyGetterVariant(kind: GetterVariantKind) {
    value = kind
    log += kind
}

@DslBuilder(elementName = "typedChild")
interface GenericChildDsl<T> {
    @DslValue var value: T?
}

@DslBuilder
interface GenericHostDsl {
    @DslChild fun typed(block: GenericChildDsl<Int>.() -> Unit)
}

@DslBuilder
interface GenericChildListHostDsl {
    @DslList(resultName = "children", child = GenericChildDsl::class)
    fun child(block: GenericChildDsl<Int>.() -> Unit)
}

data class FactoryPoint(val label: String)

object PointFactory {
    fun create(label: String): FactoryPoint = FactoryPoint(label)
}

@DslBuilder
interface FactoryPointListDsl {
    @DslList(resultName = "points", elementFactory = PointFactory::class) fun point(label: String)
}

interface InferredCurve {
    val gain: Float?
}

@DslBuilder(supertype = InferredCurve::class, resultName = "InferredCurveResult")
interface InferredCurveDsl {
    @DslValue var gain: Float?
}

@DslBuilder
interface InferredCurveHostDsl {
    @DslValue @DslChild var curve: InferredCurve?
}

@DslBuilder(supertype = MapChildValue::class, elementName = "alpha")
interface AlphaChildDsl {
    @DslValue var label: String?
}

@DslBuilder(supertype = MapChildValue::class, elementName = "beta")
interface BetaChildDsl {
    @DslValue var label: String?
}

@DslBuilder
interface MultiChildMapDsl {
    @DslMap(
        scopeName = "entries",
        children = [AlphaChildDsl::class, BetaChildDsl::class],
        converters = [MapChildConverter::class, MapChildConverter::class],
    )
    var entries: MutableMap<String, ManualEntry>
}

@DslMergeable(methodName = "combine")
data class CustomNestedMerge(
    val label: String?,
    val level: Int?,
)

@DslMergeable
data class CustomRecursiveMerge(
    @DslMerge(strategy = DslMergeStrategy.Recursive) val nested: CustomNestedMerge,
)
