package app.aaps.core.interfaces.maintenance

typealias PrefMetadataMap = Map<PrefsMetadataKey, PrefMetadata>

data class Prefs(
    val values: Map<String, String>,
    var metadata: PrefMetadataMap,
    /** Stored alarm sound file name → base64 bytes. Optional, so older readers ignore it. */
    val files: Map<String, String> = emptyMap()
)
