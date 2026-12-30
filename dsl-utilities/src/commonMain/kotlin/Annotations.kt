package top.ltfan.dslutilities

import kotlin.reflect.KClass

/**
 * Marks an interface as a DSL specification processed at compile time by the dsl-utilities-ksp
 * processor.
 *
 * For each interface annotated with [DslBuilder], the processor generates a builder class, an
 * immutable result data class, and a top-level `build…` function:
 * - Immutable properties (`val`) are required values. They are constructor parameters of the
 *   generated builder and parameters of the generated `build…` function, so the compiler enforces
 *   their presence at every call site.
 * - Mutable properties (`var`) annotated with [DslValue] or [DslList] are set inside the DSL block.
 *   A nullable [DslValue] property is optional and defaults to `null`; a non-nullable [DslValue]
 *   property defaults to the [DslValue.initial] constant or a fresh value from [DslValue.provider],
 *   and a [DslList] property starts empty.
 * - Functions annotated with [DslValue], [DslList] or [DslChild] may declare context parameters.
 *   The generated override requires the same context at the call site. Stored properties must be
 *   readable when the builder takes its snapshot outside that context.
 * - Validation expressions are emitted inline into the generated accessors and into the generated
 *   `build` function, with property names as compile-time string constants.
 * - The generated result class exposes read-only properties, so the built value is locked against
 *   modification by the type system.
 *
 * The generated result class is named after the annotated interface with a trailing `Dsl` removed,
 * or with `Result` appended when the interface name has no trailing `Dsl`. The builder class is
 * named after the annotated interface with `Builder` appended, and the build function is named
 * `build` followed by the interface's base name (the default result name). [resultName],
 * [builderName], and [functionName] override these names, and [generateFunction] controls whether
 * the build function is generated. Generic base interfaces must use concrete type arguments;
 * star-projected inherited members cannot be represented by the generated declarations.
 *
 * @param supertype The non-generic interface implemented by the generated result class. Declaring a
 *   supertype lets several result classes be collected in one list of the supertype, for example as
 *   the element type of a [DslList] property whose [DslList.children] build those result classes.
 *   When unset, the result class implements no additional interface.
 * @param resultName The name of the generated result class. When empty, the name is derived from
 *   the annotated interface.
 * @param builderName The name of the generated builder class. When empty, the name is derived from
 *   the annotated interface.
 * @param functionName The name of the generated build function. When empty, the name is derived
 *   from the annotated interface.
 * @param generateFunction Whether to generate the build function. A library that exposes its own
 *   entry point sets this to `false` and uses the generated builder class directly.
 * @param requireConfiguration Require an explicit configuration block in the generated entry point
 *   and in list child helpers. A child with this setting has no property shorthand.
 * @param buildHook An object implementing [DslBuildHook] for this spec. Its `beforeBuild` method
 *   runs before validation and the result snapshot.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class DslBuilder(
    val supertype: KClass<*> = Unit::class,
    val resultName: String = "",
    val builderName: String = "",
    val functionName: String = "",
    val generateFunction: Boolean = true,
    val requireConfiguration: Boolean = false,
    val buildHook: KClass<*> = Unit::class,
)

/**
 * Declares a value property of a [DslBuilder] interface.
 *
 * @param initial The initial value as a compile-time constant written in string form, parsed at
 *   compile time according to the property type. Supported types are [Byte], [Short], [Int],
 *   [Long], [UByte], [UShort], [UInt], [ULong], [Float], [Double], [Boolean], [Char], and [String].
 *   When omitted, the stored value is `null`, which a non-nullable property rejects. An explicit
 *   empty string is an empty [String] value, or a constant that the parsed type rejects; a [mapper]
 *   receives the parsed value unchanged, so a constant the mapper cannot handle fails when the
 *   builder is created. Trailing newlines of a [String] value are not preserved when the literal is
 *   emitted, unless the value contains an unpaired surrogate, which is rendered verbatim.
 * @param provider An object or companion object implementing [DslInitialProvider]. Its `provide`
 *   function is called once for each builder. It can initialize properties of any type and cannot
 *   be combined with [initial].
 * @param hook An object or companion object implementing [DslValueHook], invoked before property
 *   access and assignment.
 * @param validator An object or companion object implementing [DslValidator]. The generated setter
 *   calls `require` with this validator before storing the value. When unset, the property accepts
 *   every value.
 * @param mapper An object or companion object implementing [DslMapper] defining how values of the
 *   declared property type map to and from the stored representation. When unset, the property
 *   stores the declared type directly. A nullable property with a mapper requires an [initial]
 *   value.
 * @param message The message passed to `require` when validation fails. When empty, a message
 *   containing the property name is generated.
 * @param required Require an assignment before this mutable property can be read or built. An
 *   explicit `null` counts as an assignment for a nullable property. Cannot be combined with
 *   [initial] or [provider].
 * @param resultName The result property written by an abstract one-argument `Unit` function.
 *   Function setters accept a nullable value and start at `null`; each call replaces the stored
 *   value. Other arguments of this annotation retain their defaults on functions. Property
 *   declarations leave [resultName] empty.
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
 * Declares a list property of a [DslBuilder] interface. The property type is `MutableList` of the
 * element type, and the elements are mutated directly inside the DSL block. The generated result
 * class exposes the list as a read-only `List`.
 *
 * @param children DslBuilder interfaces that become element functions of the generated builder.
 *   Each child receives a function named after the child: leading parameters carry the child's
 *   required properties, and a trailing block parameter configures the child, with a default value
 *   unless the child declares `@DslChild` functions. The function builds the child value and adds
 *   it to the list. A child without required properties and without `@DslChild` functions also
 *   receives a property shorthand that adds a child built with the default configuration.
 * @param validator An object or companion object implementing [DslValidator] applied to each
 *   element in the generated `build` function. When unset, every element is accepted.
 * @param message The message passed to `require` when element validation fails. When empty, a
 *   message containing the property name is generated.
 * @param hook An object or companion object implementing [DslListHook], invoked before list access
 *   and element writes.
 * @param scopeName When nonempty, generates a separate list block with this name. Child helpers are
 *   scoped to that block, whose receiver implements [DslListScope]. Repeated blocks append to the
 *   same list.
 * @param resultName The result list appended to by an abstract one-argument `Unit` function. Other
 *   arguments of this annotation retain their defaults on functions. Property declarations leave
 *   [resultName] empty.
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslList(
    val validator: KClass<*> = Unit::class,
    val hook: KClass<*> = Unit::class,
    val children: Array<KClass<*>> = [],
    val message: String = "",
    val scopeName: String = "",
    val resultName: String = "",
)

/**
 * Declares a function of a [DslBuilder] interface as a child scope. The function declares its
 * leading parameters as the required properties of the child and ends with a parameter whose type
 * is a function with the child [DslBuilder] interface as receiver; the processor generates the
 * function body, which builds the child value and stores it. The child value is required in the
 * generated `build` function, so the child scope function is invoked before building.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
public annotation class DslChild
