package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode
import com.squareup.kotlinpoet.ksp.toClassName

internal class FactoryEmission(
    val builderName: String,
    val builder: TypeSpec,
    val functions: List<FunSpec>,
)

private class FactoryParameter(
    val name: String,
    val typeName: TypeName,
    val default: CodeBlock?,
)

/** Derives a builder, build entry, and edit helpers from an annotated factory function. */
internal fun Checker.emitFactory(
    function: KSFunctionDeclaration,
    annotation: KSAnnotation,
    context: FileContext,
): FactoryEmission? {
    val factoryName = function.simpleName.asString()
    if (function.parentDeclaration != null) {
        report(function, "@DslFromFactory applies to top-level functions.")
        return null
    }
    if (function.extensionReceiver != null) {
        report(
            function,
            "@DslFromFactory function $factoryName must not declare an extension receiver.",
        )
        return null
    }
    if (function.typeParameters.isNotEmpty()) {
        report(function, "@DslFromFactory function $factoryName must not declare type parameters.")
        return null
    }
    if (function.contextParameters.isNotEmpty()) {
        report(
            function,
            "@DslFromFactory function $factoryName must not declare context parameters.",
        )
        return null
    }
    if (Modifier.SUSPEND in function.modifiers) {
        report(function, "@DslFromFactory function $factoryName must not be suspend.")
        return null
    }
    val declaredReturn = function.returnType?.resolve()
    if (declaredReturn?.isError == true) {
        reportUnresolved(
            function,
            "The return type of @DslFromFactory function $factoryName is not resolvable yet.",
        )
        return null
    }
    val returnType = declaredReturn?.let { expandAliases(it) }
    if (returnType == null || returnType.isUnit()) {
        report(function, "@DslFromFactory function $factoryName must return a result type.")
        return null
    }
    val resultDeclaration = returnType.declaration as? KSClassDeclaration
    val resultTypeName = renderTypeName(function, returnType) ?: return null
    val resultVisibility =
        resultDeclaration?.let { effectiveVisibility(it, this) ?: return null } ?: KModifier.PUBLIC
    val builderName =
        annotation.string("builderName").takeUnless { it.isNullOrEmpty() }
            ?: "${factoryName.replaceFirstChar { it.uppercase() }}Scope"
    if (!isSimpleIdentifier(builderName)) {
        report(function, "@DslFromFactory.builderName must be a simple identifier.")
        return null
    }
    val functionName =
        annotation.string("functionName").takeUnless { it.isNullOrEmpty() }
            ?: "build${factoryName.replaceFirstChar { it.uppercase() }}"
    if (!isSimpleIdentifier(functionName)) {
        report(function, "@DslFromFactory.functionName must be a simple identifier.")
        return null
    }
    val builderVisibility = annotation.requestedVisibility("builderVisibility", KModifier.PUBLIC)
    val requestedFunctionVisibility =
        annotation.requestedVisibility("functionVisibility", KModifier.PUBLIC)
    val functionVisibility =
        restrictiveVisibility(
            listOf(requestedFunctionVisibility, builderVisibility, resultVisibility),
        )
    val buildVisibility = restrictiveVisibility(listOf(builderVisibility, resultVisibility))

    val defaultsType = annotation.type("defaults")?.takeUnless { it.isUnit() }
    val defaultsDeclaration =
        if (defaultsType == null) {
            null
        } else {
            if (defaultsType.isError) {
                reportUnresolved(function, "@DslFromFactory.defaults is not resolvable yet.")
                return null
            }
            val declaration = expandAliases(defaultsType).declaration as? KSClassDeclaration
            if (declaration == null) {
                report(
                    function,
                    "@DslFromFactory.defaults must reference an object or companion object.",
                )
                return null
            }
            declaration
        }
    val defaultsInstantiation = defaultsDeclaration?.let {
        singletonObject(function, "@DslFromFactory.defaults", it)
    }
    if (defaultsDeclaration != null && defaultsInstantiation == null) return null

    val scope = context.scope()
    val parameters = mutableListOf<FactoryParameter>()
    for (parameter in function.parameters) {
        val name = parameter.name?.asString()
        if (name == null || parameter.isVararg) {
            report(
                function,
                "@DslFromFactory function $factoryName requires named, non-vararg parameters.",
            )
            return null
        }
        scope.register(name)
        val declaredType = parameter.type.resolve()
        if (declaredType.isError) {
            reportUnresolved(
                function,
                "A parameter of @DslFromFactory function $factoryName is not resolvable yet.",
            )
            return null
        }
        val type = expandAliases(declaredType)
        val typeName = renderTypeName(parameter, declaredType, declaredType) ?: return null
        val default = defaultsDeclaration?.let { declaration ->
            defaultExpression(
                function,
                name,
                type,
                declaration,
                requireNotNull(defaultsInstantiation),
                context,
            )
        }
        if (parameter.hasDefault && default == null) {
            report(
                function,
                "@DslFromFactory cannot read the default of parameter $name; provide a matching member on ${defaultsDeclaration?.simpleName?.asString() ?: "a defaults object"}.",
            )
            return null
        }
        parameters += FactoryParameter(name, typeName, default)
    }

    val builderAnnotations = mutableListOf<AnnotationSpec>()
    builderAnnotations +=
        carrierAnnotations(
            function,
            "@DslFromFactory.builderAnnotations",
            annotation.typeArray("builderAnnotations"),
        )
    val markerType = annotation.type("marker")?.takeUnless { it.isUnit() }
    if (markerType != null) {
        if (markerType.isError) {
            reportUnresolved(function, "@DslFromFactory.marker is not resolvable yet.")
            return null
        }
        val markerDeclaration = expandAliases(markerType).declaration as? KSClassDeclaration
        if (markerDeclaration == null || !isVisible(markerDeclaration)) {
            report(function, "@DslFromFactory.marker must reference a visible annotation class.")
            return null
        }
        builderAnnotations += AnnotationSpec.builder(markerDeclaration.toClassName()).build()
    }

    val builder =
        TypeSpec.classBuilder(builderName)
            .addModifiers(builderVisibility)
            .addAnnotations(builderAnnotations)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addModifiers(builderVisibility)
                    .apply {
                        for (parameter in parameters) {
                            addParameter(parameterSpec(parameter))
                        }
                    }
                    .build(),
            )
    for (parameter in parameters) {
        builder.addProperty(
            PropertySpec.builder(parameter.name, parameter.typeName, KModifier.PUBLIC)
                .mutable(true)
                .initializer("%N", parameter.name)
                .build(),
        )
    }
    if (annotation.boolean("generateCopy") == true) {
        if (resultDeclaration == null) {
            report(function, "@DslFromFactory copy helpers require a class result type.")
            return null
        }
        val resultProperties =
            (sequenceOf(resultDeclaration.asStarProjectedType()) +
                    resultDeclaration.getAllSuperTypes())
                .mapNotNull { it.declaration as? KSClassDeclaration }
                .flatMap { it.declarations }
                .filterIsInstance<KSPropertyDeclaration>()
                .associateBy { it.simpleName.asString() }
        for (parameter in parameters) {
            if (parameter.name !in resultProperties) {
                report(
                    function,
                    "@DslFromFactory copy helpers require result property ${parameter.name} on ${resultDeclaration.simpleName.asString()}.",
                )
                return null
            }
        }
        val copyScope = context.scope()
        val copyParameter = copyScope.newName("source")
        val copyArguments = parameters.map { parameter ->
            CodeBlock.of("%N = %N.%N", parameter.name, copyParameter, parameter.name)
        }
        builder.addFunction(
            FunSpec.constructorBuilder()
                .addModifiers(KModifier.INTERNAL)
                .addParameter(copyParameter, resultTypeName)
                .callThisConstructor(copyArguments)
                .build(),
        )
    }
    val factoryReference = MemberName(function.packageName.asString(), factoryName)
    val factoryArguments =
        parameters.joinToCode(", ") { parameter ->
            CodeBlock.of("%N = %N", parameter.name, parameter.name)
        }
    builder.addFunction(
        FunSpec.builder(BUILD_FUNCTION)
            .addModifiers(buildVisibility)
            .returns(resultTypeName)
            .addStatement("return %L(%L)", context.member(factoryReference), factoryArguments)
            .build(),
    )

    val functions = mutableListOf<FunSpec>()
    if (annotation.boolean("generateFunction") != false) {
        val blockName = scope.newName(BLOCK_PARAMETER)
        val builderNameLocal = scope.newName(BUILDER_LOCAL)
        val buildFunction =
            FunSpec.builder(functionName)
                .addModifiers(functionVisibility)
                .apply {
                    for (parameter in parameters) addParameter(parameterSpec(parameter))
                    addParameter(
                        ParameterSpec.builder(
                                blockName,
                                LambdaTypeName.get(
                                    receiver =
                                        ClassName(function.packageName.asString(), builderName),
                                    returnType = UNIT,
                                ),
                            )
                            .apply {
                                if (annotation.boolean("requireConfiguration") != true) {
                                    defaultValue("{}")
                                }
                            }
                            .build(),
                    )
                }
                .returns(resultTypeName)
                .addStatement(
                    "val %N = %T(%L)",
                    builderNameLocal,
                    ClassName(function.packageName.asString(), builderName),
                    factoryArguments,
                )
                .addStatement("%N.invoke(%N)", blockName, builderNameLocal)
                .addStatement("return %N.$BUILD_FUNCTION()", builderNameLocal)
                .build()
        // Apply declaration annotations and explicit function carriers to the generated entry.
        val entryAnnotations =
            mergeAnnotations(
                listOf(
                    declarationAnnotations(function),
                    carrierAnnotations(
                        function,
                        "@DslFromFactory.functionAnnotations",
                        annotation.typeArray("functionAnnotations"),
                    ),
                ),
            )
        functions += buildFunction.toBuilder().addAnnotations(entryAnnotations).build()
    }
    if (annotation.boolean("generateCopy") == true) {
        val names = Names.of(factoryName, annotation)
        if (!isSimpleIdentifier(names.copyName) || !isSimpleIdentifier(names.editName)) {
            report(function, "@DslFromFactory.copyName and editName must be simple identifiers.")
            return null
        }
        val builderType = ClassName(function.packageName.asString(), builderName)
        functions +=
            emitCopyFunctions(
                names,
                emptyList(),
                resultTypeName,
                builderType,
                builderType,
                builderVisibility,
                resultVisibility,
                builderVisibility,
                context,
            )
    }
    return FactoryEmission(builderName, builder.build(), functions)
}

private fun parameterSpec(parameter: FactoryParameter): ParameterSpec =
    ParameterSpec.builder(parameter.name, parameter.typeName)
        .apply { parameter.default?.let(::defaultValue) }
        .build()

private fun Checker.defaultExpression(
    function: KSFunctionDeclaration,
    parameterName: String,
    parameterType: KSType,
    defaults: KSClassDeclaration,
    defaultsInstantiation: Instantiation,
    context: FileContext,
): CodeBlock? {
    val property =
        defaults.declarations.filterIsInstance<KSPropertyDeclaration>().firstOrNull {
            it.simpleName.asString() == parameterName
        }
    if (property != null && isAccessibleFromGeneratedCode(property)) {
        val propertyType = property.type.resolve()
        if (accepts(parameterType, propertyType, function)) {
            return CodeBlock.of("%L.%N", defaultsInstantiation.code(context), parameterName)
        }
    }
    val functionCandidate =
        defaults.declarations.filterIsInstance<KSFunctionDeclaration>().firstOrNull { candidate ->
            candidate.simpleName.asString() == parameterName &&
                candidate.parameters.isEmpty() &&
                !candidate.isSuspendFunction() &&
                isAccessibleFromGeneratedCode(candidate)
        }
    if (functionCandidate != null) {
        val returnType = functionCandidate.returnType?.resolve()
        if (returnType != null && accepts(parameterType, returnType, function)) {
            return CodeBlock.of("%L.%N()", defaultsInstantiation.code(context), parameterName)
        }
    }
    return null
}

private fun KSFunctionDeclaration.isSuspendFunction(): Boolean = Modifier.SUSPEND in modifiers
