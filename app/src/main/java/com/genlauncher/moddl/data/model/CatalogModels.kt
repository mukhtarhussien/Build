
package com.genlauncher.moddl.data.model

object CatalogEndpoints {
    const val ZERO_HOUR_INDEX =
        "https://raw.githubusercontent.com/p0ls3r/GenLauncherModsData/master/ReposModificationDataZH4.yaml"
    const val GENERALS_INDEX =
        "https://raw.githubusercontent.com/p0ls3r/GenLauncherModsData/master/ReposModificationDataGenerals3.yaml"
}

enum class GameEdition { ZERO_HOUR, GENERALS }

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
    val sourceUrl: String,
) {
    val usesS3Backend: Boolean
        get() = !s3HostLink.isNullOrBlank() && !s3FolderName.isNullOrBlank()
}

data class ModFileInfo(
    val fileName: String,
    val eTag: String,
    val size: Long,
)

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
