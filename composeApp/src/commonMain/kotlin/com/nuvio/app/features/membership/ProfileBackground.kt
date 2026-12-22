package com.nuvio.app.features.membership

import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.normalizedAvatarUrl

sealed interface ProfileBackgroundSelection {
    data class Catalog(val id: String) : ProfileBackgroundSelection
    data class Custom(val url: String) : ProfileBackgroundSelection
}

fun resolveProfileBackground(
    profile: NuvioProfile,
    entitlements: CosmeticEntitlements,
): ProfileBackgroundSelection? {
    if (!entitlements.includes(CosmeticEntitlement.PROFILE_BACKGROUNDS)) return null
    // Re-validate at consumption: a synced/imported value must not reach
    // the image loader as file://, data: or another local scheme.
    normalizedAvatarUrl(profile.profileBackgroundUrl)?.let {
        return ProfileBackgroundSelection.Custom(it)
    }
    profile.profileBackgroundId?.trim()?.takeIf { it.isNotBlank() }?.let {
        return ProfileBackgroundSelection.Catalog(it)
    }
    return null
}
