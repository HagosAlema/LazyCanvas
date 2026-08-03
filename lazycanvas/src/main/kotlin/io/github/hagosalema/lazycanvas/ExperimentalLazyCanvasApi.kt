package io.github.hagosalema.lazycanvas

/**
 * Marks API that is not covered by LazyCanvas's compatibility promises and may
 * change or disappear in any release, including patch releases.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "This LazyCanvas API is experimental and can change or be removed " +
        "in any release. Opt in with @OptIn(ExperimentalLazyCanvasApi::class).",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
public annotation class ExperimentalLazyCanvasApi
