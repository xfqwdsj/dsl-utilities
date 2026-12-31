package top.ltfan.dslutilities

/** Shared contract for named list blocks in generated DSLs. */
public interface DslListScope<T> {
    public val elements: MutableList<T>

    /** Appends one element through the generated list storage. */
    public fun add(element: T) {
        elements.add(element)
    }

    /** Appends every element in [values] through the generated list storage. */
    public fun addAll(values: Collection<T>) {
        elements.addAll(values)
    }

    /** Appends every value in [values] through the generated list storage. */
    public fun addAll(vararg values: T) {
        elements.addAll(values)
    }
}
