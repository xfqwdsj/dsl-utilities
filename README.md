# dsl-utilities

A Kotlin multiplatform library providing compile-time DSL builder generation
through [Kotlin Symbol Processing (KSP)](https://kotlinlang.org/docs/ksp-overview.html).

By default, the processor turns an `@DslBuilder` interface into a builder, a result data
class with read-only properties, and a top-level `build…` function. You can also build
existing types through constructors or factories. Standalone annotations generate enum
shortcuts, aliases, and merge functions for existing declarations.

## Usage

Add the library and the KSP processor to a module:

```kotlin
plugins {
    kotlin("multiplatform")
    id("com.google.devtools.ksp")
}

kotlin {
    jvm()
    // other targets…
}

dependencies {
    implementation("top.ltfan.dslutilities:dsl-utilities:<version>")
    add("kspJvm", "top.ltfan.dslutilities:dsl-utilities-ksp:<version>")
}
```

An Android target uses the `kspAndroid` configuration instead of `kspJvm`.

Declare a DSL specification:

```kotlin
object NonBlankValidator : DslValidator<String> {
    override fun validate(value: String) = value.isNotBlank()
}

object UpperCaseMapper : DslMapper<String, String> {
    override fun toStored(value: String) = value.lowercase()
    override fun toValue(stored: String) = stored.uppercase()
}

@DslBuilder
interface PersonDsl {
    // `val` properties are required values; the compiler enforces their
    // presence at every call site of the generated build function.
    val name: String

    @DslValue(validator = NonBlankValidator::class, message = "The title must not be blank.")
    val title: String

    // `var` properties are set inside the DSL block. Nullable properties
    // are optional and default to null.
    @DslValue
    var nickname: String?

    // `initial` carries a compile-time constant; `mapper` transforms values
    // between the declared type and the stored representation; `validator`
    // rejects values in the generated setter.
    @DslValue(initial = "default", mapper = UpperCaseMapper::class)
    var prepared: String

    // List properties are mutated inside the DSL block; their elements are
    // validated when the value is built.
    @DslList(validator = NonBlankValidator::class, message = "The tags must not be blank.")
    var tags: MutableList<String>
}
```

The processor generates `PersonDslBuilder`, the immutable result class
`Person`, and `buildPerson`:

```kotlin
val person = buildPerson(name = "LTFan", title = "Author") {
    nickname = "Fan"
    prepared = "Prepared"
    tags.add("kotlin")
}

person.name                 // "LTFan"
person.prepared             // "PREPARED"
person.tags                 // read-only list
// person.nickname = "x"    // compile error: the result exposes no setters
```

## Property semantics

| Declaration                       | Meaning                                                         |
|-----------------------------------|-----------------------------------------------------------------|
| `val name: String`                | Required value, a parameter of the generated build function     |
| `@DslValue var p: String`         | DSL value with a compile-time `initial` constant                |
| `@DslValue var p: String?`        | Optional DSL value defaulting to `null`                         |
| `@DslValue(required = true)`      | Mutable DSL value that must be assigned before access or build  |
| `@DslValue(provider = …::class)`  | Calls a provider once for each new builder                      |
| `@DslValue(hook = …::class)`      | Runs hooks before property reads and writes                     |
| `@DslValue(validator = …::class)` | Value accepted only when the validator passes                   |
| `@DslValue(mapper = …::class)`    | Value transformed between the declared type and the stored type |
| `@DslList var p: MutableList<T>`  | DSL list, exposed as a read-only `List` in the result           |
| `@DslList(hook = …::class)`       | Runs hooks before list access and element writes                |
| `@DslList(scopeName = "items")`   | Generates an `items { … }` block with its own list scope        |
| `@DslMap var p: MutableMap<K, V>` | DSL map, exposed as a read-only `Map` in the result             |
| `@DslSet var p: MutableSet<T>`    | DSL set, exposed as a read-only `Set` in the result             |
| `@DslParameter val p: T`          | Promotes a value to a builder and build-entry parameter         |
| `@DslAlias("name")`               | Generates a forwarding property or function alias               |

A required nullable value treats an explicit `null` assignment as assigned.
Named list blocks append on repeated invocation; each block receiver implements
`DslListScope<T>`, so extensions can work across lists of the same element type.
`@DslBuilder(requireConfiguration = true)` requires a block for its build
function and child helper, and omits the child's property shorthand.
`@DslBuilder(buildHook = MyHook::class)` accepts an object implementing
`DslBuildHook<Spec>`; `beforeBuild(scope)` runs before build-time validation
and the result snapshot.

Provider, hook, validator, and mapper implementations must be declared as an `object` or companion
object. Providers implement `DslInitialProvider<T>` and can return values of any property type.
Validators implement `DslValidator<T>`; mappers implement `DslMapper<I, O>`.

Value hooks implement `DslValueHook<T>`. List hooks implement `DslListHook<T>`;
the generated builder wraps a hooked list so direct `add` and indexed
assignments also invoke `beforeSet`.

### Context parameters

DSL functions can require context parameters. Supply the context at the call site.
Only ordinary arguments and child results contribute to the built value.

```kotlin
class Editor

@DslBuilder
interface DocumentDsl {
    @DslList(resultName = "lines")
    context(_: Editor)
    fun append(line: String)
}

val document = buildDocument {
    context(Editor()) { append("First line") }
}
```

Declare context requirements on functions. The builder reads stored properties when
`build()` runs, after the calling context may have ended. A stored callback can itself
have a context function type, such as `context(Editor) (String) -> Unit`.

The `infix` and `operator` modifiers on `@DslList` functions are preserved on generated
overrides. With `elementFactory` and `receiverParameter`, an extension receiver can feed a
constructor parameter:

```kotlin
data class Point(val x: Int, val y: Int)

@DslBuilder
interface PointsDsl {
    @DslList(
        resultName = "points",
        elementFactory = Point::class,
        receiverParameter = "x",
    )
    infix operator fun Int.plus(y: Int)
}

val points = buildPoints {
    1 + 2
    3 plus 4
}
```

Generated aliases and enum variants retain context parameters, `infix`, and `operator`
modifiers when their source declarations use them.

## Composition

Nested scopes and lists of children are declared in the spec, and the
processor generates the composition functions:

```kotlin
sealed interface Event

@DslBuilder(supertype = Event::class)
interface TransientEventDsl {
    @DslValue
    var intensity: Float?
}

@DslBuilder(supertype = Event::class)
interface ContinuousEventDsl {
    val at: Int

    @DslValue
    var label: String?
}

@DslBuilder
interface EventsDsl {
    // Generates `event`-style element functions on the block receiver:
    //   fun transientEvent(block: TransientEventDsl.() -> Unit = {})
    //   val transientEvent: Unit          // shorthand for the default child
    //   fun continuousEvent(at: Int, block: ContinuousEventDsl.() -> Unit = {})
    @DslList(children = [TransientEventDsl::class, ContinuousEventDsl::class])
    var events: MutableList<Event>
}

@DslBuilder
interface PatternDsl {
    // Generates the function body, which builds the child and stores it.
    @DslChild
    fun events(block: EventsDsl.() -> Unit = {})
}
```

```kotlin
val pattern = buildPattern {
    events {
        transientEvent { intensity = 0.8f }
        transientEvent
        continuousEvent(at = 20) { label = "low" }
    }
}
```

`@DslList(children = …)` generates a function per child. Its parameters include the child's
required inputs and properties promoted with `@DslParameter`. Use `elementName` on the
child spec to choose the function name. A child that requires configuration needs an explicit
block. Children callable without arguments can also expose a property shorthand.

`@DslBuilder(supertype = …)` lets several child results share a list element type.
`@DslChild` on a function delegates construction to the child builder. Public builders allow
inline build and element functions. Entries that use an internal builder keep construction
inside the generated function.

## Enumerated variants and aliases

`@DslVariants` generates entry functions for every constant of an enum parameter. It can
annotate a handwritten function, a DSL member function, or an enum-valued property. A
function parameter is selected with `parameter`; when omitted, the unique enum parameter is
used. `prefix`, `suffix`, `exclude`, and `rename` control generated names. `defaults` supplies
explicit default expressions for generated parameters. For trailing parameters with source
defaults, shorter overloads delegate to the original function so Kotlin evaluates the defaults.
Supply explicit expressions for defaults before required parameters. With `shorthand = true`,
a non-generic extension that needs no arguments, context, or coroutine also gets a property shortcut.

```kotlin
enum class Primitive { Click, QuickRise, Legacy }

@DslBuilder
interface HapticDsl {
    @DslValue var selected: Primitive?
    @DslValue(initial = "1") var scale: Float

    @DslVariants(suffix = "Fallback", exclude = ["Legacy"], rename = ["QuickRise=quick"])
    @DslValue
    var fallback: Primitive?
}

@DslVariants(
    parameter = "primitive",
    prefix = "play",
    suffix = "Effect",
    exclude = ["Legacy"],
    rename = ["QuickRise=quick"],
    defaults = ["strength = 0.5f"],
)
fun HapticDsl.applyPrimitive(primitive: Primitive, strength: Float) {
    selected = primitive
    scale = strength
}

val effect = buildHaptic {
    playClickEffect(0.8f)
    quickFallback
}
```

This generates `playClickEffect`, `playQuickEffect`, their zero-argument property shortcuts,
and `clickFallback`/`quickFallback` assignment properties. Annotations declared on enum
entries are copied to generated functions and getters. Getter-only annotations are attached
to the generated getter.

`@DslAlias` is repeatable on DSL and top-level properties or functions. Property aliases
forward reads and writes, and function aliases forward calls with the same receiver,
context parameters, and overloads that omit trailing defaulted arguments.

```kotlin
@DslBuilder
interface AliasDsl {
    @DslAlias("caption")
    @DslAlias("headline")
    @DslValue
    var text: String

    @DslAlias("assignValue")
    @DslValue(resultName = "count")
    fun setCount(count: Int?)
}

@DslAlias("incrementByOne")
fun increment(value: Int): Int = value + 1
```

## Entry parameters and generated declarations

`@DslParameter` promotes a `val` or `var` to a parameter of the generated builder and
build-entry function. `order` controls parameter order; parameters with equal order keep
declaration order. `name` changes the generated parameter name. On `val` properties,
`initial` and `provider` provide the default value; on `var` properties, use `@DslValue`'s
`initial` or `provider`. A `DslInitialProvider` is evaluated once per builder or entry call,
not once in every generated wrapper.

```kotlin
object DefaultDuration : DslInitialProvider<Int> {
    override fun provide(): Int = 60
}

@DslBuilder(resultName = "Effect", functionName = "Effect")
interface EffectDsl {
    @DslParameter(order = 0, name = "repeat", initial = "-1")
    val repeat: Int

    @DslParameter(order = 1, provider = DefaultDuration::class)
    val duration: Int

    @DslValue(initial = "0.5") var strength: Float
}
```

`@DslBuilder` allows a build function and a result class to share a name. Use
`generateFunction = false`, `builderName`, `resultName`, and `functionName` to control the
generated surface.

Platform and tooling annotations are controlled explicitly:

- `@DslAnnotationBundle` marks an annotation class whose annotations are copied.
- `@DslUseAnnotations` applies annotation carriers to the generated builder.
- `builderAnnotations`, `resultAnnotations`, and `functionAnnotations` apply carriers to
  the generated builder, result, and build function.
- `marker` applies a `@DslMarker` annotation to the generated builder and generated list,
  map, and set scope classes.

A direct non-carrier annotation attached with default arguments is emitted as-is. Bundle
annotations carry arguments such as API levels onto generated declarations.

## Collection entries and conversion

### Lists

`@DslList` supports convenience overloads through `additions`: `Element`, `Collection`,
`Vararg`, and `Constructor` (`DslListAddition`). `additionName` chooses the overload name;
`scopeName` creates a block receiver implementing `DslListScope<T>` with `add` and `addAll`.
Every direct write path still operates on the builder's hooked list when a list hook is
configured.

```kotlin
@DslList(
    scopeName = "intensity",
    additions = [
        DslListAddition.Element,
        DslListAddition.Collection,
        DslListAddition.Vararg,
        DslListAddition.Constructor,
    ],
    additionName = "intensity",
)
var intensity: MutableList<Keyframe>
```

Child entries can use `child`, `children`, `converter`, and `converters`. A converter is a
`DslFactory<ChildResult, Element>` and can convert a child result into a different element
type. `elementFactory` creates an element from constructor or object-factory parameters;
`receiverParameter` maps an extension receiver to a factory parameter. Child properties
marked with `@DslParameter` become parameters of the generated child helper.

### Maps and sets

`@DslMap` creates map storage, optional named `DslMapScope` blocks, and keyed child entries.
`entryName` names the child entry function, `keyProperty` selects which child parameter
receives the map key, and `children`/`converters` provide multiple child entry forms.
`duplicateKey` selects `Replace`, `KeepExisting`, `Reject`, or `Merge`. `Merge` calls a
`DslMerger` supplied through `merger` with the new value first and the existing value second.
Otherwise it uses the method named by `@DslMergeable(methodName = …)` on the value type,
defaulting to `mergeWith`. Duplicate-key policies apply to generated entry functions and
named scope `put` and `set` calls. Direct writes to `elements` use ordinary map semantics.

```kotlin
object SumMerger : DslMerger<Int> {
    override fun merge(override: Int, fallback: Int): Int = override + fallback
}

@DslMap(
    scopeName = "scores",
    duplicateKey = DslMapDuplicateStrategy.Merge,
    merger = SumMerger::class,
)
var scores: MutableMap<String, Int>
```

`DslMapScope` provides `put`, `putAll`, `set`, `remove`, and `clear`. Map properties and
entry functions also accept `validator` and `keyValidator`; validation runs during `build`.

A builder-valued map declares the child DSL as the map value type and uses `child`:

```kotlin
@DslBuilder(generateCopy = true, editInvoke = true)
interface OptionRulesDsl<T> {
    @DslValue var value: T?

    @DslMap(
        child = OptionRulesDsl::class,
        entryName = "at",
        duplicateKey = DslMapDuplicateStrategy.KeepExisting,
    )
    var children: MutableMap<String, OptionRulesDsl<T>>
}
```

The builder stores `OptionRulesDsl<T>` values, the generated result exposes
`Map<String, OptionRules<T>>`, and `build()` snapshots every child recursively. With
`KeepExisting`, `at(key) { ... }` reuses an existing child builder and continues configuring
it. A parent with `generateCopy = true` copies these entries by calling the child's generated
copy helper, so the child must also enable `generateCopy` and the child entry must not use a
converter. `duplicateKey = Merge` is not supported for builder-valued child storage.

`@DslSet` provides set storage and `DslSetScope<T>` with `add`, `addAll` (collection and
vararg), `remove`, and `clear`. `@DslMap` and `@DslSet` can also annotate entry functions,
using `resultName` to name the generated result property.

## Property-level child DSLs

`@DslChild` on a mutable `@DslValue` property generates a same-named block function that
builds the child and assigns it to the property. The child can be named explicitly with
`child = ChildDsl::class` or inferred from the property type by looking for a matching
`<Type>Dsl` interface. `converter` converts the child result to the property type.

```kotlin
@DslBuilder
interface CurvesDsl {
    @DslValue var intensity: Float?
}

@DslBuilder
interface OptionsDsl {
    @DslValue
    @DslChild(child = CurvesDsl::class, converter = CurvesConverter::class)
    var curves: Curves?
}
```

Both `curves { intensity = 0.8f }` and `curves = existingCurves` remain available.

## Results, factories, copy, edit, and merge

The default result is a generated immutable data class. Set `generateResult = false` to
return an existing type instead:

```kotlin
data class Config(val enabled: Boolean, val label: String?)

@DslBuilder(generateResult = false, resultType = Config::class)
interface ConfigDsl {
    @DslValue(initial = "true") var enabled: Boolean
    @DslValue var label: String?
}
```

When `factory` is set to an object implementing `DslFactory<Spec, Result>`, `build()` calls
the factory after validation. The result type can be inferred from the factory contract or
declared alongside it.

`@DslFromFactory` derives the inverse surface from an existing top-level factory function.
Its parameters become mutable builder properties and the generated `build()` calls the
factory with named arguments. A `defaults` object supplies initial values for parameters
that have defaults in the source function.

```kotlin
object Defaults {
    val width = 10
    val height = 20
}

@DslFromFactory(
    builderName = "HighlightBuilder",
    defaults = Defaults::class,
)
fun createHighlight(width: Int = 10, height: Int = 20): Highlight =
    Highlight(width, height)
```

### Copy and incremental edit

Enable `generateCopy` to get `Result.toBuilder()` and `Result.edit { }`. Set `editInvoke = true`
to add `operator fun Result.invoke { }`. `reuseEqual = true` returns the original instance
when the edited result is equal. List, map, and set storage is copied, so edits do not mutate
the original result; assigning `null` clears an optional value.

```kotlin
@DslBuilder(generateCopy = true, editInvoke = true)
interface StyleDsl {
    @DslValue(initial = "red") var color: String
    @DslValue var overlay: String?
}

val edited = style.edit { overlay = null }
val rebuilt = style.toBuilder().apply { color = "blue" }.build()
val invoked = style { color = "green" }
```

### Merging

`@DslMergeable` generates `Result.mergeWith(fallback)` for a data class or a generated result
type. `@DslMerge` configures individual properties:

- `Fallback` uses the receiver value when non-null and otherwise the fallback value.
- `Replace` keeps the receiver value.
- `Recursive` calls the nested `mergeWith` method, or the nested `@DslMergeable` method
  named by its `methodName`.
- `Custom` delegates to a `DslMerger` supplied with `merger`.

Nested `@DslMergeable` values merge recursively by default; nullable values fall back to the
other side whenever either side is `null`. `reuseEqual` controls whether an equal merge result
returns one of the input instances.

## Public scopes and visibility

A public scope interface can hide the internal specification and builder used for storage:

```kotlin
interface PanelScope {
    @DslList(resultName = "items")
    fun item(value: String)
}

@DslBuilder(
    scope = PanelScope::class,
    builderVisibility = DslVisibility.Internal,
    resultVisibility = DslVisibility.Public,
    functionVisibility = DslVisibility.Public,
    resultName = "PanelSnapshot",
    functionName = "panel",
)
internal interface PanelSpec : PanelScope
```

`panel { item("first"); item("second") }` is a public non-inline entry function returning
`PanelSnapshot`; the builder and its private storage stay internal. `DslVisibility` accepts
`Inherit`, `Public`, and `Internal` for builder, result, and function declarations.
Generated named collection scopes follow the same visibility rules.

## Generics and recursive structures

A `@DslBuilder` interface may declare type parameters. Generated builders, results, build
functions, named scopes, list entries, and child helpers carry the same type parameters.
Child blocks such as `GenericChildDsl<Int>.() -> Unit` specialize the child builder and
result types instead of leaking an unbound type variable.

Recursive generic configuration trees work with a builder-valued `@DslMap` as shown in the
map section. `generateCopy` also supports these trees when the recursive child enables its
own copy helper. For generic builder specs, use function aliases in place of property
aliases or property variants.

## Generated names

The generated names follow the annotated interface name, and each can be
overridden:

| Declaration                              | Generated                                             |
|------------------------------------------|-------------------------------------------------------|
| `@DslBuilder interface PersonDsl`        | `PersonDslBuilder`, `Person`, `buildPerson`           |
| `@DslBuilder interface Config`           | `ConfigBuilder`, `ConfigResult`, `buildConfig`        |
| `@DslBuilder(resultName = "Palette")`    | result class `Palette`                                |
| `@DslBuilder(builderName = "Assembler")` | builder class `Assembler`                             |
| `@DslBuilder(functionName = "person")`   | build function `person`                               |
| `@DslBuilder(generateFunction = false)`  | no build function; the builder class is used directly |
| `@DslBuilder(generateCopy = true)`        | result `toBuilder` and `edit` helpers                 |
| `@DslBuilder(factory = …)`                | uses the factory result instead of a generated data class |
| `@DslFromFactory`                         | builder and build function derived from a factory function |

## Compatibility and explicit limits

Generated code aliases imports when DSL members shadow referenced declarations.
Check generated names against handwritten extensions when adding new entry points.

The processor enforces these limits.

- Standalone `@DslAlias` and `@DslVariants` functions must be non-generic.
- Generic builder specs support function aliases and function variants. Property aliases
  and property variants require a non-generic spec.
- `@DslFromFactory` accepts non-generic, non-suspending top-level functions with named,
  non-vararg parameters and no extension receiver or context parameters.
- Builder-valued maps support `Replace`, `KeepExisting`, and `Reject`. Copying these maps
  requires a child with `generateCopy = true` and no converter.

## Publishing generated code from a library

A library that ships DSLs can run the processor on `commonMain` so that the
generated declarations are part of the published metadata and are visible to
every target and to the library's consumers. Wire the metadata output into
`commonMain` and make the other KSP and compilation tasks run after the
metadata task:

```kotlin
kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
        }
    }
}

tasks.configureEach {
    if (name.startsWith("ksp") && name != "kspCommonMainKotlinMetadata") {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    if (name != "kspCommonMainKotlinMetadata") {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}
tasks.withType<Jar>().configureEach {
    if (name.contains("sourcesJar", ignoreCase = true)) {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}

dependencies {
    add("kspCommonMainMetadata", "top.ltfan.dslutilities:dsl-utilities-ksp:<version>")
}
```

The generated classes then appear in the JVM/Android jars, the native klibs,
the common metadata jar, and the sources jar. A library that exposes its own
entry point instead sets `@DslBuilder(generateFunction = false)` and works
with the generated builder class.

## Migrating from 2.x

Version 3 is a new major line. Validator and mapper implementations must be objects or
companion objects; class-based implementations are removed. The expanded generated surface
can add overloads, extension properties, or entry functions whose names overlap handwritten
helpers. The processor reports signature conflicts and does not insert compatibility shims.
Use the explicit naming attributes on `@DslBuilder` and `@DslFromFactory`, or rename the
handwritten helper, when an overlap is intentional.

## Migrating from 1.x

Version 2.0 replaces the hand-written `ValueDsl`, `Value`, and
`DslMutableList` API, along with the value and list property types that
supported them, with annotation-driven generation, so code written against
the 1.x DSL helpers does not compile unchanged. Rewrite a 1.x
specification as a plain interface whose members carry `@DslValue`,
`@DslList`, and `@DslChild` as shown in [Usage](#usage), and add the KSP
processor to the consuming module; the generated builders, results, and
`build…` functions follow the shapes described in this document.

## Modules

- `dsl-utilities` — the annotations, providers, hooks, validators, and mappers.
  See the [module build script](dsl-utilities/build.gradle.kts) for supported targets.
- `dsl-utilities-ksp` — the KSP processor generating the builders.

## License

[MIT](https://opensource.org/license/mit/)
