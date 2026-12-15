package com.vortexae.editor.settings

/**
 * BYOK (Bring Your Own API Key) contract for any FUTURE cloud/AI feature.
 *
 * Phase 0 ships no cloud feature and stores no keys. This interface exists
 * so the rule is enforced by design, not by memory:
 *  - Zero paid server dependencies: the app never calls a developer-run backend.
 *  - If a cloud/AI feature is added, the user supplies their own API key,
 *    it is stored only on-device (Android Keystore-backed storage), and the
 *    feature stays off until the user opts in.
 *  - The core editor (projects, media, cache, exports) must keep working
 *    fully offline with no key configured.
 */
interface ByokSettings {
    /** True only when the user has explicitly added their own key. */
    val hasUserKey: Boolean

    /** Provider the user's key belongs to, e.g. "gemini", "openai". Null if none. */
    val provider: String?
}

/** Phase 0 implementation: no key, no cloud. */
object NoCloudByokSettings : ByokSettings {
    override val hasUserKey: Boolean = false
    override val provider: String? = null
}
