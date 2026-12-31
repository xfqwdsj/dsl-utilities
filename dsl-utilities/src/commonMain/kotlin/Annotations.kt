package top.ltfan.dslutilities

import kotlin.reflect.KClass

/** Controls the visibility requested for a generated declaration. */
public enum class DslVisibility {
    /** Derives visibility from the annotated declaration and its dependencies. */
    Inherit,

    /** Emits a public declaration when every referenced type is accessible. */
    Public,

    /** Emits an internal declaration. */
    Internal,
}

/** Selects convenience entry points generated for a list property. */
public enum class DslListAddition {
    /** Adds a function taking one element. */
    Element,

    /** Adds a function taking a collection of elements. */
    Collection,

    /** Adds a function taking a variable number of elements. */
    Vararg,

    /** Adds one function per accessible element constructor. */
    Constructor,
}

/** Selects how a generated map entry handles an existing key. */
public enum class DslMapDuplicateStrategy {
    /** Stores the new value in place of the existing value. */
    Replace,

    /** Retains the existing value. Keyed child blocks continue configuring the retained builder. */
    KeepExisting,

    /** Rejects the new value when the key already exists. */
    Reject,

    /** Combines the existing and new values with the configured merge operation. */
    Merge,
}

/** Selects how a property participates in generated configuration merging. */
public enum class DslMergeStrategy {
    /** Uses a non-null receiver value and otherwise falls back to the argument. */
    Fallback,

    /** Always keeps the receiver value. */
    Replace,

    /** Recursively merges values that declare a generated merge function. */
    Recursive,

    /** Delegates to the object referenced by [DslMerge.merger]. */
    Custom,
}

/**
 * Marks an interface as a DSL specification processed at compile time by the dsl-utilities-ksp
 * processor.
 *
 * The processor generates a builder class, an optional immutable result data class, and an optional
 * top-level build function. Immutable properties are constructor parameters; mutable properties
 * annotated with [DslValue], [DslList], [DslMap], or [DslSet] are configured inside the DSL block.
 * Properties annotated with [DslParameter] also become parameters of the builder and build entry.
 *
 * @param supertype An interface implemented by a generated result data class.
 * @param resultName Name of the generated result data class.
 * @param builderName Name of the generated builder class.
 * @param functionName Name of the generated build function.
 * @param resultType Existing result type returned by the builder when [generateResult] is false.
 *   When [factory] is unset, the processor constructs this type through a matching constructor.
 * @param factory An object implementing [DslFactory] that creates the final result from the DSL
 *   interface. Set `generateResult = false`. The processor infers the result type from the factory
 *   contract when [resultType] is omitted.
 * @param scope Public DSL receiver interface. When set, generated entry points expose this scope
 *   instead of the specification interface. The specification must implement the scope.
 * @param elementName Name used when this specification appears as a child element. When empty, the
 *   name derives from the specification name.
 * @param generateFunction Whether to generate the top-level build function.
 * @param generateResult Whether to generate an immutable result data class.
 * @param requireConfiguration Require an explicit configuration block in generated entry points.
 * @param generateCopy Generate builder creation and edit helpers from the result type.
 * @param copyName Name of the generated `Result.toBuilder()` function.
 * @param editName Name of the generated `Result.edit {}` function.
 * @param editInvoke Also generate an `operator fun Result.invoke {}` edit entry.
 * @param reuseEqual Return the original result instance when an edit produces an equal value.
 * @param builderVisibility Requested visibility of the generated builder class.
 * @param resultVisibility Requested visibility of the generated result data class.
 * @param functionVisibility Requested visibility of generated entry functions.
 * @param buildHook An object implementing [DslBuildHook] invoked before validation and
 *   snapshotting.
 * @param marker A DSL marker annotation applied to generated receiver types.
 * @param builderAnnotations Annotation carriers applied to the generated builder class.
 * @param resultAnnotations Annotation carriers applied to the generated result class.
 * @param functionAnnotations Annotation carriers applied to the generated build function.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class DslBuilder(
    val supertype: KClass<*> = Unit::class,
    val resultName: String = "",
    val builderName: String = "",
    val functionName: String = "",
    val resultType: KClass<*> = Unit::class,
    val factory: KClass<*> = Unit::class,
    val scope: KClass<*> = Unit::class,
    val elementName: String = "",
    val generateFunction: Boolean = true,
    val generateResult: Boolean = true,
    val requireConfiguration: Boolean = false,
    val generateCopy: Boolean = false,
    val copyName: String = "toBuilder",
    val editName: String = "edit",
    val editInvoke: Boolean = false,
    val reuseEqual: Boolean = true,
    val builderVisibility: DslVisibility = DslVisibility.Inherit,
    val resultVisibility: DslVisibility = DslVisibility.Inherit,
    val functionVisibility: DslVisibility = DslVisibility.Inherit,
    val buildHook: KClass<*> = Unit::class,
    val marker: KClass<*> = Unit::class,
    val builderAnnotations: Array<KClass<*>> = [],
    val resultAnnotations: Array<KClass<*>> = [],
    val functionAnnotations: Array<KClass<*>> = [],
)

/**
 * Declares a value property or setter function of a [DslBuilder] interface.
 *
 * @param initial Compile-time constant written in string form and parsed according to the property
 *   type. Supported scalar types are primitive numeric types, unsigned types, [Boolean], [Char],
 *   and [String].
 * @param provider An object implementing [DslInitialProvider], called once when a builder is
 *   created. Cannot be combined with [initial].
 * @param hook An object implementing [DslValueHook].
 * @param validator An object implementing [DslValidator] applied to assigned values.
 * @param mapper An object implementing [DslMapper] between the declared and stored representations.
 * @param message Message used when validation fails.
 * @param required Require an assignment before reading or building the property.
 * @param resultName Result property written by an abstract one-argument `Unit` setter function.
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslValue(
    val initial: String = "",
    val provider: KClass<*> = Unit::class,
    val hook: KClass<*> = Unit::class,
    val validator: KClass<*> = Unit::class,
    val mapper: KClass<*> = Unit::class,
    val message: String = "",
    val required: Boolean = false,
    val resultName: String = "",
)

/**
 * Exposes a property as a builder constructor and build-entry parameter.
 *
 * @param order Relative position of the parameter in generated constructors and build entry
 *   functions. Parameters with the same order keep declaration order.
 * @param name Parameter name when it differs from the property name.
 * @param initial Compile-time constant used as the parameter default. Applies to `val` properties.
 * @param provider An object implementing [DslInitialProvider] used as the parameter default.
 *   Applies to `val` properties and cannot be combined with [initial].
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class DslParameter(
    val order: Int = 0,
    val name: String = "",
    val initial: String = "",
    val provider: KClass<*> = Unit::class,
)

/**
 * Declares list storage or a list entry function on a [DslBuilder] interface.
 *
 * @param validator An object implementing [DslValidator] applied to every element at build time.
 * @param hook An object implementing [DslListHook].
 * @param children Child DSL specifications that receive generated element helpers.
 * @param converters Converters applied to [children], positionally matching that array.
 * @param converter Converter applied when [child] is configured.
 * @param child Child DSL specification used by an entry function.
 * @param elementFactory A class constructor or object factory used by an entry function to create
 *   the list element from its parameters.
 * @param additions Convenience overloads generated for a list property.
 * @param additionName Base name of generated additions; defaults to [scopeName] or the property
 *   name.
 * @param receiverParameter Factory parameter that receives an extension receiver.
 * @param message Message used when validation fails.
 * @param scopeName Name of a generated list block implementing [DslListScope].
 * @param resultName Result list property populated by an annotated entry function.
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslList(
    val validator: KClass<*> = Unit::class,
    val hook: KClass<*> = Unit::class,
    val children: Array<KClass<*>> = [],
    val converters: Array<KClass<*>> = [],
    val converter: KClass<*> = Unit::class,
    val child: KClass<*> = Unit::class,
    val elementFactory: KClass<*> = Unit::class,
    val additions: Array<DslListAddition> = [],
    val additionName: String = "",
    val receiverParameter: String = "",
    val message: String = "",
    val scopeName: String = "",
    val resultName: String = "",
)

/**
 * Declares map storage or a map entry function on a [DslBuilder] interface.
 *
 * @param validator An object implementing [DslValidator] applied to map values at build time.
 * @param keyValidator An object implementing [DslValidator] applied to map keys at build time.
 * @param child Child DSL specification used for keyed builder entries.
 * @param converter Converter applied to the result of [child].
 * @param children Child DSL specifications that receive generated map entry helpers.
 * @param converters Converters applied to [children], positionally matching that array.
 * @param duplicateKey Strategy for generated entries that reuse an existing key.
 * @param merger Combines the new value with the existing value for [DslMapDuplicateStrategy.Merge].
 *   By default, generated entries use the method named by [DslMergeable.methodName] or `mergeWith`.
 * @param keyProperty Property of a child specification that receives the map key.
 * @param scopeName Name of a generated map block implementing [DslMapScope].
 * @param entryName Name of the generated keyed child entry function.
 * @param message Message used when validation fails.
 * @param resultName Result map property populated by an annotated entry function.
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslMap(
    val validator: KClass<*> = Unit::class,
    val keyValidator: KClass<*> = Unit::class,
    val child: KClass<*> = Unit::class,
    val converter: KClass<*> = Unit::class,
    val children: Array<KClass<*>> = [],
    val converters: Array<KClass<*>> = [],
    val duplicateKey: DslMapDuplicateStrategy = DslMapDuplicateStrategy.Replace,
    val merger: KClass<*> = Unit::class,
    val keyProperty: String = "key",
    val scopeName: String = "",
    val entryName: String = "",
    val message: String = "",
    val resultName: String = "",
)

/** Declares set storage or a set entry function on a [DslBuilder] interface. */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslSet(
    val validator: KClass<*> = Unit::class,
    val scopeName: String = "",
    val message: String = "",
    val resultName: String = "",
)

/**
 * Declares a child DSL scope function or a property populated by a child DSL block.
 *
 * On a function, the last parameter is a function type whose receiver is the child DSL interface.
 * On a property, the processor generates a same-named block function that builds the child and
 * assigns it to the property.
 *
 * @param child Child DSL interface. On a property, an empty value infers the interface from the
 *   property type by appending `Dsl`.
 * @param converter An object implementing [DslFactory] that converts the child result before it is
 *   assigned or added.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class DslChild(
    val child: KClass<*> = Unit::class,
    val converter: KClass<*> = Unit::class,
)

/**
 * Adds an alternative name for a DSL property or function.
 *
 * Property aliases forward reads and writes to the original property. Function aliases forward
 * calls with the same receiver, context parameters, and value parameter types. Shorter overloads
 * let the source function evaluate trailing default arguments.
 *
 * @param name Alternative name of the generated alias.
 */
@Repeatable
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslAlias(val name: String)

/**
 * Copies annotations from referenced carrier annotation classes onto generated declarations.
 *
 * A carrier annotation class is applied directly with its default arguments. A carrier annotated
 * with [DslAnnotationBundle] contributes the annotations declared on the carrier instead, which
 * carries annotation arguments such as API levels into generated declarations.
 */
@Repeatable
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class DslUseAnnotations(vararg val value: KClass<*>)

/**
 * Marks an annotation class as a reusable bundle for [DslUseAnnotations] and generated annotations.
 */
@Target(AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class DslAnnotationBundle

/**
 * Generates enum-entry shortcuts for an existing DSL function or enum-valued property.
 *
 * @param parameter Name of the enum parameter of an annotated function. When empty, a unique enum
 *   parameter is detected.
 * @param prefix Prefix prepended to every generated name.
 * @param suffix Suffix appended to every generated name.
 * @param exclude Enum entry names omitted from generation.
 * @param rename Entry-to-name pairs in `Entry=Name` form.
 * @param defaults Parameter default expressions in `parameter = expression` form for defaults KSP
 *   cannot read from the function declaration. Overloads omit trailing defaulted parameters so the
 *   source function evaluates their defaults.
 * @param shorthand Also generate a property on a non-generic receiver when the entry can be called
 *   without arguments, context parameters, or a coroutine.
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class DslVariants(
    val parameter: String = "",
    val prefix: String = "",
    val suffix: String = "",
    val exclude: Array<String> = [],
    val rename: Array<String> = [],
    val defaults: Array<String> = [],
    val shorthand: Boolean = true,
)

/**
 * Generates layered configuration merge operations for a class or generated result type.
 *
 * @param methodName Name of the generated extension function.
 * @param reuseEqual Return the receiver or fallback instance when it already equals the merge
 *   result.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class DslMergeable(
    val methodName: String = "mergeWith",
    val reuseEqual: Boolean = true,
)

/**
 * Configures how one property participates in a generated [DslMergeable] operation.
 *
 * @param strategy Merge strategy for the property.
 * @param merger An object implementing [DslMerger] used by [DslMergeStrategy.Custom].
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class DslMerge(
    val strategy: DslMergeStrategy = DslMergeStrategy.Fallback,
    val merger: KClass<*> = Unit::class,
)

/**
 * Derives a builder and build function from an existing factory function.
 *
 * The factory parameters become mutable builder properties. Parameters with defaults read their
 * initial values from [defaults]; required parameters remain required builder inputs. The generated
 * build operation calls the annotated factory with named arguments.
 *
 * @param builderName Name of the generated builder class.
 * @param functionName Name of the generated top-level build function.
 * @param defaults An object whose matching properties or zero-argument functions provide default
 *   parameter values.
 * @param marker A DSL marker annotation applied to the generated builder class.
 * @param generateFunction Whether to generate the top-level build function.
 * @param requireConfiguration Require an explicit configuration block in the generated build
 *   function.
 * @param generateCopy Generate builder creation and edit helpers from the result type.
 * @param copyName Name of the generated `Result.toBuilder()` function.
 * @param editName Name of the generated `Result.edit {}` function.
 * @param editInvoke Also generate an `operator fun Result.invoke {}` edit entry.
 * @param reuseEqual Return the original result instance when an edit produces an equal value.
 * @param builderVisibility Requested visibility of the generated builder class.
 * @param functionVisibility Requested visibility of the generated build function.
 * @param builderAnnotations Annotation carriers applied to the generated builder class.
 * @param functionAnnotations Annotation carriers applied to the generated build function.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslFromFactory(
    val builderName: String = "",
    val functionName: String = "",
    val defaults: KClass<*> = Unit::class,
    val marker: KClass<*> = Unit::class,
    val generateFunction: Boolean = true,
    val requireConfiguration: Boolean = false,
    val generateCopy: Boolean = false,
    val copyName: String = "toBuilder",
    val editName: String = "edit",
    val editInvoke: Boolean = false,
    val reuseEqual: Boolean = true,
    val builderVisibility: DslVisibility = DslVisibility.Inherit,
    val functionVisibility: DslVisibility = DslVisibility.Inherit,
    val builderAnnotations: Array<KClass<*>> = [],
    val functionAnnotations: Array<KClass<*>> = [],
)
