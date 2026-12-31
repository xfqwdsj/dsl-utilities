package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.Visibility
import com.google.devtools.ksp.validate
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/** Processes top-level `@DslVariants` declarations into focused extension files. */
internal fun DslProcessor.processStandaloneVariants(
    resolver: Resolver,
    deferred: MutableList<KSAnnotated>,
) {
    for (annotated in resolver.getSymbolsWithAnnotation(DSL_VARIANTS_ANNOTATION)) {
        if (!annotated.validate(apiFeatures = apiFeatures)) {
            deferred += annotated
            continue
        }
        val symbol = annotated as? KSDeclaration ?: continue
        if (symbol.parentDeclaration != null) continue
        val packageName = symbol.packageName.asString()
        val checker = Checker(resolver, logger, packageName)
        val context =
            FileContext(
                declarationsInPackage(resolver, packageName).mapTo(mutableSetOf()) {
                    it.simpleName.asString()
                },
                packageName,
            )
        val visibility =
            topLevelVisibility(symbol, checker)
                ?: run {
                    if (checker.onlyUnresolved()) deferred += symbol else checker.flush()
                    continue
                }
        val annotation = symbol.annotation(DSL_VARIANTS_ANNOTATION) ?: continue
        val emission =
            when (symbol) {
                is KSFunctionDeclaration ->
                    checker.emitFunctionVariants(
                        symbol,
                        emptyMap(),
                        annotation,
                        null,
                        visibility,
                        context,
                    )
                is KSPropertyDeclaration ->
                    checker.emitPropertyVariants(symbol, annotation, null, visibility)
                else -> null
            }
        if (emission == null) {
            if (checker.onlyUnresolved()) deferred += symbol else checker.flush()
            continue
        }
        emission.functions.forEach { context.register(it.name) }
        emission.properties.forEach { context.register(it.name) }
        val fileName =
            nextAuxiliaryFileName(packageName, "${symbol.simpleName.asString()}DslVariants")
        auxiliaryFile(
            symbol = symbol,
            packageName = packageName,
            fileName = fileName,
            checker = checker,
            context = context,
            build = {
                addFunctions(emission.functions)
                addProperties(emission.properties)
            },
        )
        checker.flush()
    }
}

/** Processes top-level `@DslAlias` declarations into forwarding extension files. */
internal fun DslProcessor.processStandaloneAliases(
    resolver: Resolver,
    deferred: MutableList<KSAnnotated>,
) {
    for (annotated in resolver.getSymbolsWithAnnotation(DSL_ALIAS_ANNOTATION)) {
        if (!annotated.validate(apiFeatures = apiFeatures)) {
            deferred += annotated
            continue
        }
        val symbol = annotated as? KSDeclaration ?: continue
        if (symbol.parentDeclaration != null) continue
        val packageName = symbol.packageName.asString()
        val checker = Checker(resolver, logger, packageName)
        val context =
            FileContext(
                declarationsInPackage(resolver, packageName).mapTo(mutableSetOf()) {
                    it.simpleName.asString()
                },
                packageName,
            )
        val visibility =
            topLevelVisibility(symbol, checker)
                ?: run {
                    if (checker.onlyUnresolved()) deferred += symbol else checker.flush()
                    continue
                }
        val aliasNames = symbol.annotations(DSL_ALIAS_ANNOTATION).mapNotNull { it.string("name") }
        if (aliasNames.isEmpty()) {
            checker.report(symbol, "@DslAlias requires a nonempty name.")
            checker.flush()
            continue
        }
        val functions = mutableListOf<FunSpec>()
        val properties = mutableListOf<PropertySpec>()
        var unresolved = false
        for (aliasName in aliasNames) {
            if (!isSimpleIdentifier(aliasName) || aliasName == symbol.simpleName.asString()) {
                checker.report(
                    symbol,
                    "@DslAlias name $aliasName must be a simple identifier different from the source name.",
                )
                continue
            }
            when (symbol) {
                is KSFunctionDeclaration -> {
                    val alias =
                        checker.emitStandaloneFunctionAlias(symbol, aliasName, visibility, context)
                    if (alias == null && checker.onlyUnresolved()) unresolved = true
                    alias?.let(functions::addAll)
                }
                is KSPropertyDeclaration -> {
                    val alias = checker.emitStandalonePropertyAlias(symbol, aliasName, visibility)
                    if (alias == null && checker.onlyUnresolved()) unresolved = true
                    alias?.let(properties::add)
                }
            }
        }
        if (unresolved) {
            deferred += symbol
            continue
        }
        if (functions.isEmpty() && properties.isEmpty()) {
            checker.flush()
            continue
        }
        functions.forEach { context.register(it.name) }
        properties.forEach { context.register(it.name) }
        val fileName =
            nextAuxiliaryFileName(packageName, "${symbol.simpleName.asString()}DslAliases")
        auxiliaryFile(
            symbol = symbol,
            packageName = packageName,
            fileName = fileName,
            checker = checker,
            context = context,
            build = {
                addFunctions(functions)
                addProperties(properties)
            },
        )
        checker.flush()
    }
}

/** Processes standalone `@DslMergeable` classes into merge extension files. */
internal fun DslProcessor.processStandaloneMergeable(
    resolver: Resolver,
    deferred: MutableList<KSAnnotated>,
) {
    for (annotated in resolver.getSymbolsWithAnnotation(DSL_MERGEABLE_ANNOTATION)) {
        if (!annotated.validate(apiFeatures = apiFeatures)) {
            deferred += annotated
            continue
        }
        val declaration = annotated as? KSClassDeclaration ?: continue
        if (declaration.annotation(DSL_BUILDER_ANNOTATION) != null) continue
        if (declaration.classKind != ClassKind.CLASS) continue
        val packageName = declaration.packageName.asString()
        val checker = Checker(resolver, logger, packageName)
        val context =
            FileContext(
                declarationsInPackage(resolver, packageName).mapTo(mutableSetOf()) {
                    it.simpleName.asString()
                },
                packageName,
            )
        val annotation = declaration.annotation(DSL_MERGEABLE_ANNOTATION) ?: continue
        val merge = checker.emitStandaloneMerge(declaration, annotation, context)
        if (merge == null) {
            if (checker.onlyUnresolved()) deferred += declaration else checker.flush()
            continue
        }
        context.register(merge.name)
        val fileName =
            nextAuxiliaryFileName(packageName, "${declaration.simpleName.asString()}DslMerge")
        auxiliaryFile(
            symbol = declaration,
            packageName = packageName,
            fileName = fileName,
            checker = checker,
            context = context,
            build = { addFunction(merge) },
        )
        checker.flush()
    }
}

/** Processes `@DslFromFactory` functions into derived builder files. */
internal fun DslProcessor.processFactories(
    resolver: Resolver,
    deferred: MutableList<KSAnnotated>,
) {
    for (annotated in resolver.getSymbolsWithAnnotation(DSL_FROM_FACTORY_ANNOTATION)) {
        if (!annotated.validate(apiFeatures = apiFeatures)) {
            deferred += annotated
            continue
        }
        val function = annotated as? KSFunctionDeclaration ?: continue
        val packageName = function.packageName.asString()
        val checker = Checker(resolver, logger, packageName)
        val context =
            FileContext(
                declarationsInPackage(resolver, packageName).mapTo(mutableSetOf()) {
                    it.simpleName.asString()
                },
                packageName,
            )
        val annotation = function.annotation(DSL_FROM_FACTORY_ANNOTATION) ?: continue
        val emission = checker.emitFactory(function, annotation, context)
        if (emission == null) {
            if (checker.onlyUnresolved()) deferred += function else checker.flush()
            continue
        }
        context.registerType(emission.builderName)
        emission.functions.forEach { context.register(it.name) }
        val fileName = nextAuxiliaryFileName(packageName, emission.builderName)
        auxiliaryFile(
            symbol = function,
            packageName = packageName,
            fileName = fileName,
            checker = checker,
            context = context,
            build = {
                addType(emission.builder)
                addFunctions(emission.functions)
            },
        )
        checker.flush()
    }
}

private fun topLevelVisibility(symbol: KSDeclaration, checker: Checker): KModifier? {
    return when (symbol.getVisibility()) {
        Visibility.PRIVATE,
        Visibility.PROTECTED,
        Visibility.LOCAL -> {
            checker.report(symbol, "The annotated declaration must be visible from generated code.")
            null
        }
        Visibility.INTERNAL -> KModifier.INTERNAL
        else -> KModifier.PUBLIC
    }
}

private fun DslProcessor.nextAuxiliaryFileName(packageName: String, base: String): String {
    val key = if (packageName.isEmpty()) base else "$packageName.$base"
    val count = auxiliaryFileCounts.merge(key, 1, Int::plus) ?: 1
    return if (count == 1) base else "${base}${count}"
}

private fun DslProcessor.auxiliaryFile(
    symbol: KSDeclaration,
    packageName: String,
    fileName: String,
    checker: Checker,
    context: FileContext,
    build: FileSpec.Builder.() -> Unit,
): Boolean? {
    if (!checker.valid) return null
    val spec =
        FileSpec.builder(packageName, fileName)
            .addFileComment(
                "Generated by dsl-utilities-ksp from %L. Do not edit.",
                symbol.qualifiedName?.asString() ?: symbol.simpleName.asString(),
            )
            .apply(build)
            .apply { context.applyTo(this) }
            .build()
    return try {
        codeGenerator
            .createNewFile(
                Dependencies(
                    aggregating = true,
                    *symbol.containingFile?.let { arrayOf(it) } ?: emptyArray(),
                ),
                packageName,
                fileName,
            )
            .let { stream ->
                OutputStreamWriter(stream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(spec.toString())
                }
            }
        true
    } catch (_: FileAlreadyExistsException) {
        checker.report(symbol, "Generated file $fileName already exists in $packageName.")
        null
    }
}
