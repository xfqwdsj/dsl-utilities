package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSAnnotation
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.NameAllocator

/**
 * Lowercases the first character of [name] unless the second character is uppercase, so an acronym
 * like `HTMLDsl` keeps its spelling.
 */
internal fun decapitalize(name: String): String =
    if (name.length >= 2 && name[1].isUpperCase()) name
    else name.replaceFirstChar { it.lowercase() }

/**
 * Returns `true` when [name] is a simple identifier that can name a generated declaration. Names
 * with separators or other characters cannot be emitted as class or function names; hard keywords
 * can, because KotlinPoet emits them quoted with backticks.
 */
internal fun isSimpleIdentifier(name: String): Boolean =
    NameAllocator(preallocateKeywords = false).newName(name) == name

/**
 * The names of the generated classes and function for one DslBuilder interface, derived from the
 * interface name and overridden by the `@DslBuilder` annotation arguments.
 */
internal class Names(
    val resultName: String,
    val builderName: String,
    val functionName: String,
    val generateFunction: Boolean,
    val generateResult: Boolean = true,
    val generateCopy: Boolean = false,
    val copyName: String = "toBuilder",
    val editName: String = "edit",
    val editInvoke: Boolean = false,
    val reuseEqual: Boolean = true,
) {
    fun builderType(packageName: String): ClassName = ClassName(packageName, builderName)

    fun resultType(packageName: String): ClassName = ClassName(packageName, resultName)

    companion object {
        fun of(specName: String, annotation: KSAnnotation?): Names {
            val baseName = derivedBaseName(specName)
            val defaultResult = if (baseName == specName) "${specName}Result" else baseName
            val defaultBuilder = "${specName}Builder"
            val defaultFunction = "build$baseName"
            val resultName =
                annotation?.string("resultName").takeUnless { it.isNullOrEmpty() } ?: defaultResult
            val builderName =
                annotation?.string("builderName").takeUnless { it.isNullOrEmpty() }
                    ?: defaultBuilder
            val generateFunction = annotation?.boolean("generateFunction") ?: true
            val generateResult = annotation?.boolean("generateResult") ?: true
            val generateCopy = annotation?.boolean("generateCopy") ?: false
            val copyName =
                annotation?.string("copyName").takeUnless { it.isNullOrEmpty() } ?: "toBuilder"
            val editName =
                annotation?.string("editName").takeUnless { it.isNullOrEmpty() } ?: "edit"
            val editInvoke = annotation?.boolean("editInvoke") ?: false
            val reuseEqual = annotation?.boolean("reuseEqual") ?: true
            val functionName =
                annotation?.string("functionName").takeUnless { it.isNullOrEmpty() }
                    ?: defaultFunction.takeIf { generateFunction }.orEmpty()
            return Names(
                resultName,
                builderName,
                functionName,
                generateFunction,
                generateResult,
                generateCopy,
                copyName,
                editName,
                editInvoke,
                reuseEqual,
            )
        }
    }
}

/**
 * The name of a DslBuilder interface without its `Dsl` suffix; the name itself when it has no
 * suffix or the suffix is the whole name. The result, builder and function names derive from this
 * base.
 */
internal fun derivedBaseName(specName: String): String =
    specName.removeSuffix("Dsl").takeIf { it.isNotEmpty() } ?: specName

internal fun KSAnnotation?.requestedVisibility(field: String, fallback: KModifier): KModifier =
    when (this?.enumNames(field)?.firstOrNull()) {
        "Public" -> KModifier.PUBLIC
        "Internal" -> KModifier.INTERNAL
        else -> fallback
    }
