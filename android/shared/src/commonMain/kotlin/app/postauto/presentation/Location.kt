package app.postauto.presentation

/** What tapping "near me" should do. */
enum class LocationStep { LOCATE, ASK, OPEN_SETTINGS }

/**
 * [granted]: location permission is given. [canAsk]: the system will still show its permission prompt (iOS: never
 * asked; Android: not yet refused, or refused once with a rationale allowed). Otherwise only the settings can allow it.
 */
fun locationStep(granted: Boolean, canAsk: Boolean): LocationStep = when {
    granted -> LocationStep.LOCATE
    canAsk -> LocationStep.ASK
    else -> LocationStep.OPEN_SETTINGS
}
