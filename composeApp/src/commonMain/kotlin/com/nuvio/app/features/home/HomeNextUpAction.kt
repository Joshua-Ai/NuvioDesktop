package com.nuvio.app.features.home

import com.nuvio.app.features.details.SeriesPrimaryAction

/**
 * Whether the primary action of a series offers nothing the next-up row should show.
 *
 * A resume of an unfinished episode gets a button on the detail screen but is not "next up":
 * the row already shows it as progress. A rewatch run is a real offer and passes through
 * (it reaches the resolver as `rewatchRun`, not as a primary action).
 *
 * Enhanced also rejects a "watch again" restart via `SeriesPrimaryAction.isWatchAgain`;
 * Desktop's action has no such flag yet, so that case cannot be distinguished here.
 */
internal fun homeNextUpOffersNothing(action: SeriesPrimaryAction): Boolean =
    action.resumePositionMs != null
