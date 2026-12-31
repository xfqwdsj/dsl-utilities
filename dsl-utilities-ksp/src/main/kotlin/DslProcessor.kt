package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.buildApiFeatures
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.validate

/**
 * Generates builders and their configured result types and entry points from `@DslBuilder` specs.
 * Standalone generators handle variants, aliases, merge extensions, and factory-derived builders.
 */
class DslProcessor(
    internal val codeGenerator: CodeGenerator,
    internal val logger: KSPLogger,
) : SymbolProcessor {
    override val apiFeatures = buildApiFeatures {
        enableBackingFields = true
        enableContextParameters = true
    }

    internal val generatedTypeOwners = mutableMapOf<String, String>()

    /** Generated type names by lowercase spelling, so case-only conflicts are visible. */
    internal val generatedTypeSpellings = mutableMapOf<String, String>()
    internal val generatedFunctionOwners =
        mutableMapOf<String, MutableList<Pair<String, GeneratedSignature>>>()
    internal val generatedPropertyOwners = mutableMapOf<String, String>()
    internal val reportedStarProjections = mutableSetOf<String>()
    internal var packageDeclarations: MutableMap<String, List<KSDeclaration>>? = null
    internal val auxiliaryFileCounts = mutableMapOf<String, Int>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        packageDeclarations = null
        val deferred = mutableListOf<KSAnnotated>()
        for (symbol in resolver.getSymbolsWithAnnotation(DSL_BUILDER_ANNOTATION)) {
            // KSP's validation covers unresolved declarations referenced from
            // the annotated symbol, including types produced by other
            // processors in a later round.
            if (!symbol.validate(apiFeatures = apiFeatures)) {
                deferred += symbol
                continue
            }
            val spec = symbol as? KSClassDeclaration ?: continue
            if (!generate(spec, resolver)) deferred += spec
        }
        processStandaloneVariants(resolver, deferred)
        processStandaloneAliases(resolver, deferred)
        processStandaloneMergeable(resolver, deferred)
        processFactories(resolver, deferred)
        return deferred
    }
}

/** Provides [DslProcessor] to the KSP runtime through the service loader. */
class DslProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): DslProcessor =
        DslProcessor(environment.codeGenerator, environment.logger)
}
