package dev.tesserakt.rdf.types

import dev.tesserakt.concurrent.CopyOnGrowConcurrentList
import dev.tesserakt.concurrent.SegmentedConcurrentList
import dev.tesserakt.rdf.types.impl.MutableEncodingContextImpl
import java.util.concurrent.ConcurrentHashMap

/**
 * Constructs a new [dev.tesserakt.rdf.types.MutableEncodingContext] instance with the
 *  various [MutableEncodingContextBuilder] properties satisfied.
 */
actual fun MutableEncodingContext(builder: MutableEncodingContextBuilder.() -> Unit): MutableEncodingContext {
    val opts = MutableEncodingContextBuilder().apply(builder)
    return when {
        opts.concurrent -> {
            MutableEncodingContextImpl(
                encoder = ConcurrentHashMap(opts.initialCapacity),
                decoder = when (opts.priority) {
                    // single backing array: fastest lookups, but growing requires copying
                    EncodingContextPriority.PrioritizeDecodePerformance -> CopyOnGrowConcurrentList(opts.initialCapacity)
                    // never copies when growing, but lookups first have to resolve their segment
                    EncodingContextPriority.PrioritizeEncodePerformance -> SegmentedConcurrentList(opts.initialCapacity)
                },
            )
        }
        else -> {
            MutableEncodingContextImpl(opts.initialCapacity)
        }
    }
}
