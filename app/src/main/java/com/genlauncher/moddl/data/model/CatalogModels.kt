package com.genlauncher.moddl.data.model

/**
 * Mirrors the real GenLauncher protocol, reverse-engineered from the public source at
 * https://github.com/p0ls3r/GenLauncher (GenLauncherNet/DataClasses/*.cs) and confirmed against
 * live catalog files at https://github.com/p0ls3r/GenLauncherModsData.
 *
 * This is NOT a new API: every URL/field here is read exactly the way the original desktop
 * client reads it, so this app can browse/download from the *same* live catalog.
 */

/** The two master index URLs (GenLauncherNet/EntryPoint.cs). Each is a small YAML file on GitHub raw. */
object CatalogEndpoints {
    const val ZERO_HOUR_INDEX =
        "https://raw.githubusercontent.com/p0ls3r/GenLauncherModsData/master/ReposModificationDataZH4.yaml"
    const val GENERALS_INDEX =
        "https://raw.githubusercontent.com/p0ls3r/GenLauncherModsData/master/ReposModificationDataGenerals3.yaml"
}

enum class GameEdition { ZERO_HOUR, GENERALS }

/** One row of the master index's `modDatas` list (DataClasses/ReposModsData.cs -> ModAddonsAndPatchesRawData). */
data class ModIndexEntry(
    val modName: String,
    val modLink: String,
    val modPatches: List<String> = emptyList(),
    val modAddons: List<String> = emptyList(),
    val edition: GameEdition,
)

enum class ModificationType {
    MOD, ADDON, PATCH, ADVERTISING, EXECUTABLE, UNKNOWN
}

/**
 * The per-mod manifest a `ModLink`/`ModPatches`/`ModAddons` URL resolves to.
 * Mirrors GenLauncherNet/DataClasses/ReposModificationsVersion.cs (`ModificationReposVersion`) field-for-field.
 */
data class ModManifest(
    val modificationType: ModificationType = ModificationType.MOD,
    val name: String,
    val version: String?,
    val simpleDownloadLink: String?,
    val uiImageSourceLink: String?,
    val discordLink: String?,
    val modDbLink: String?,
    val newsLink: String?,
    val dependenceName: String?,
    val s3HostLink: String?,
    val s3BucketName: String?,
    val s3FolderName: String?,
    val s3HostPublicKey: String?,
    val s3HostSecretKey: String?,
    val networkInfo: String?,
    val deprecated: Boolean = false,
    val supportLink: String?,
    val exceptionNames: List<String> = emptyList(),
    val additionalFileNames: List<String> = emptyList(),
    val executableFileName: String?,
    val replacesOriginalGameFile: Boolean = false,
    val replacesOriginalWbFile: Boolean = false,
    /** Not part of the upstream schema: where we fetched this manifest from, kept for debugging/attribution. */
    val sourceUrl: String,
) {
    /** Mirrors UpdaterFactory.CreateUpdater(): an S3-backed mod needs both of these. */
    val usesS3Backend: Boolean
        get() = !s3HostLink.isNullOrBlank() && !s3FolderName.isNullOrBlank()
}

/** One file inside an S3-backed mod version, as returned by ListObjectsV2 (mirrors `ModificationFileInfo`). */
data class ModFileInfo(
    val fileName: String,
    val eTag: String,
    val size: Long,
)

/** A mod merged with all of its known patch/addon manifests, ready for the UI list. */
data class CatalogMod(
    val index: ModIndexEntry,
    val main: ModManifest?,
    val patches: List<ModManifest>,
    val addons: List<ModManifest>,
) {
    val displayName: String get() = main?.name ?: index.modName
    val displayVersion: String? get() = main?.version
    val imageUrl: String? get() = main?.uiImageSourceLink
    val isDeprecated: Boolean get() = main?.deprecated == true
}
