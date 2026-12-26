/* The few pieces of Java the shared song matcher (TrackMatcher.kt) leans on, for a platform that has none. */
@file:Suppress("unused", "ObjectPropertyName")

package java.text

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping

internal object Normalizer {
    enum class Form { NFD, NFKC }
    @Suppress("CAST_NEVER_SUCCEEDS")
    fun normalize(text: CharSequence, form: Form): String = (text.toString() as NSString).let {
        when (form) { Form.NFD -> it.decomposedStringWithCanonicalMapping; Form.NFKC -> it.precomposedStringWithCompatibilityMapping }
    }
}
