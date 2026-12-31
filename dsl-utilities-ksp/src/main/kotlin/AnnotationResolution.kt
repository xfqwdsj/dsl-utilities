package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ksp.toAnnotationSpec
import com.squareup.kotlinpoet.ksp.toClassName

/** Resolves annotation carriers referenced by a generated-declaration annotation array. */
internal fun Checker.carrierAnnotations(
    symbol: KSAnnotated,
    role: String,
    types: List<KSType>,
): List<AnnotationSpec> {
    val result = mutableListOf<AnnotationSpec>()
    for (type in types) {
        if (type.isError) {
            reportUnresolved(symbol, "An annotation carrier of $role is not resolvable yet.")
            continue
        }
        val declaration = expandAliases(type).declaration as? KSClassDeclaration
        if (declaration == null) {
            report(symbol, "An annotation carrier of $role must reference an annotation class.")
            continue
        }
        if (!isVisible(declaration) || !isAccessibleFromGeneratedCode(declaration)) {
            report(symbol, "An annotation carrier of $role is not visible from generated code.")
            continue
        }
        if (declaration.annotation(DSL_ANNOTATION_BUNDLE_ANNOTATION) != null) {
            val custom =
                declaration.annotations
                    .filter { annotation ->
                        val name =
                            annotation.annotationType
                                .resolve()
                                .declaration
                                .qualifiedName
                                ?.asString()
                        name !in META_ANNOTATIONS &&
                            name != DSL_ANNOTATION_BUNDLE_ANNOTATION &&
                            name?.startsWith(KOTLIN_INTERNAL_PREFIX) != true
                    }
                    .toList()
            for (annotation in custom) {
                if (!areAnnotationArgumentsVisible(annotation)) {
                    report(
                        symbol,
                        "An annotation argument of $role is not visible from generated code.",
                    )
                    continue
                }
                result += annotation.toAnnotationSpec()
            }
        } else {
            val constructor = declaration.primaryConstructor
            val hasRequiredArguments = constructor?.parameters?.any { !it.hasDefault } == true
            if (hasRequiredArguments) {
                report(
                    symbol,
                    "The annotation carrier ${declaration.simpleName.asString()} of $role requires arguments; mark it with @DslAnnotationBundle and declare the target annotations on it.",
                )
                continue
            }
            result += AnnotationSpec.builder(declaration.toClassName()).build()
        }
    }
    return result
}

/** Returns annotations copied from [declaration] and its `@DslUseAnnotations` carriers. */
internal fun Checker.declarationAnnotations(declaration: KSAnnotated): List<AnnotationSpec> {
    val direct = mutableListOf<AnnotationSpec>()
    for (annotation in declaration.annotations) {
        val name = annotation.annotationType.resolve().declaration.qualifiedName?.asString()
        if (name == null || name in DSL_ANNOTATIONS || name.startsWith(KOTLIN_INTERNAL_PREFIX)) {
            continue
        }
        if (!areAnnotationArgumentsVisible(annotation)) {
            report(
                declaration,
                "An annotation argument on ${symbolDescription(declaration)} is not visible from generated code.",
            )
            continue
        }
        direct += annotation.toAnnotationSpec()
    }
    val carriers = mutableListOf<AnnotationSpec>()
    for (annotation in declaration.annotations(DSL_USE_ANNOTATIONS_ANNOTATION)) {
        carriers +=
            carrierAnnotations(declaration, "@DslUseAnnotations", annotation.typeArray("value"))
    }
    return mergeAnnotations(listOf(direct, carriers))
}

/** Returns annotations requested through `@DslUseAnnotations` on [declaration]. */
internal fun Checker.useAnnotations(declaration: KSAnnotated): List<AnnotationSpec> {
    val result = mutableListOf<AnnotationSpec>()
    for (annotation in declaration.annotations(DSL_USE_ANNOTATIONS_ANNOTATION)) {
        result +=
            carrierAnnotations(declaration, "@DslUseAnnotations", annotation.typeArray("value"))
    }
    return result
}

/** Returns the annotations copied from enum entries when generating variants. */
internal fun Checker.variantAnnotations(entry: KSDeclaration): List<AnnotationSpec> {
    val result = mutableListOf<AnnotationSpec>()
    for (annotation in entry.annotations) {
        val name = annotation.annotationType.resolve().declaration.qualifiedName?.asString()
        if (name == null || name in DSL_ANNOTATIONS || name.startsWith(KOTLIN_INTERNAL_PREFIX)) {
            continue
        }
        if (!areAnnotationArgumentsVisible(annotation)) {
            report(
                entry,
                "An annotation argument of enum entry ${entry.simpleName.asString()} is not visible from generated code.",
            )
            continue
        }
        result += annotation.toAnnotationSpec()
    }
    return result
}

/**
 * Splits annotations for generated extension properties into declarations applicable to the
 * property and declarations that need a getter use-site target. An annotation that targets both
 * stays on the property declaration; an annotation that only supports a getter is attached to the
 * generated getter, and an annotation that supports neither is omitted from the property.
 */
internal fun Checker.splitPropertyAnnotations(
    annotations: List<AnnotationSpec>,
): Pair<List<AnnotationSpec>, List<AnnotationSpec>> {
    val property = mutableListOf<AnnotationSpec>()
    val getter = mutableListOf<AnnotationSpec>()
    for (annotation in annotations) {
        if (annotation.useSiteTarget != null) {
            property += annotation
            continue
        }
        val targets = annotationTargets(annotation)
        val allowsProperty = targets == null || "PROPERTY" in targets
        val allowsGetter = targets == null || "PROPERTY_GETTER" in targets
        when {
            allowsProperty -> property += annotation
            allowsGetter -> getter += annotation
        }
    }
    return property to getter
}

private fun Checker.annotationTargets(annotation: AnnotationSpec): Set<String>? {
    val className =
        when (val type = annotation.typeName) {
            is ClassName -> type
            is ParameterizedTypeName -> type.rawType
            else -> return null
        }
    val declaration =
        resolver.getClassDeclarationByName(
            resolver.getKSNameFromString(className.canonicalName),
        ) ?: return null
    val target = declaration.annotation(TARGET_ANNOTATION) ?: return null
    return target.enumNames("allowedTargets").toSet()
}
