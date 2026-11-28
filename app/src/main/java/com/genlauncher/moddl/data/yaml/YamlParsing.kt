package com.genlauncher.moddl.data.yaml

import com.genlauncher.moddl.data.model.GameEdition
import com.genlauncher.moddl.data.model.ModIndexEntry
import com.genlauncher.moddl.data.model.ModManifest
import com.genlauncher.moddl.data.model.ModificationType
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * The master index and the per-mod manifests are plain YAML written by many different modders
 * by hand, deserialized on the original client with YamlDotNet's default (exact-name, but
 * tolerant) Deserializer. Rather than binding to a strict bean shape -- which breaks the moment
 * one community file uses "Moddblink" or omits a field -- we parse into a generic case-insensitive
 * map and read fields defensively, exactly as forgiving as the real client needs to be in practice.
 */
private fun newYaml(): Yaml = Yaml(SafeConstructor(LoaderOptions()))

/** Case-insensitive, defensive lookup over a parsed YAML mapping. */
class YamlMap(private val raw: Map<*, *>) {
    private val lower: Map<String, Any?> = raw.entries.associate { (k, v) -> k.toString().lowercase() to v }

    fun str(vararg keys: String): String? {
        for (k in keys) {
            val v = lower[k.lowercase()] ?: continue
            val s = v.toString()
            if (s.isNotBlank()) return s
        }
        return null
    }

    fun bool(vararg keys: String): Boolean {
        for (k in keys) {
            val v = lower[k.lowercase()] ?: continue
            return when (v) {
                is Boolean -> v
                is String -> v.equals("true", ignoreCase = true)
                else -> false
            }
        }
        return false
    }

    @Suppress("UNCHECKED_CAST")
    fun stringList(vararg keys: String): List<String> {
        for (k in keys) {
            val v = lower[k.lowercase()] ?: continue
            if (v is List<*>) return v.filterNotNull().map { it.toString() }
        }
        return emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    fun mapList(vararg keys: String): List<Map<*, *>> {
        for (k in keys) {
            val v = lower[k.lowercase()] ?: continue
            if (v is List<*>) return v.filterIsInstance<Map<*, *>>()
        }
        return emptyList()
    }

    fun raw(): Map<*, *> = raw
}

object CatalogYaml {

    /** Parses one master index file (ReposModificationData*.yaml) -> its `modDatas` rows. */
    fun parseIndex(yamlText: String, edition: GameEdition): List<ModIndexEntry> {
        val root = newYaml().load<Any>(yamlText) as? Map<*, *> ?: return emptyList()
        val map = YamlMap(root)
        return map.mapList("modDatas", "ModDatas").mapNotNull { row ->
            val r = YamlMap(row)
            val name = r.str("ModName") ?: return@mapNotNull null
            val link = r.str("ModLink") ?: return@mapNotNull null
            ModIndexEntry(
                modName = name,
                modLink = link,
                modPatches = r.stringList("ModPatches"),
                modAddons = r.stringList("ModAddons"),
                edition = edition,
            )
        }
    }

    /** Parses one per-mod manifest (GenLauncherData.yaml or similar) -> `ModManifest`. */
    fun parseManifest(yamlText: String, sourceUrl: String): ModManifest? {
        val root = newYaml().load<Any>(yamlText) as? Map<*, *> ?: return null
        val m = YamlMap(root)

        val name = m.str("Name") ?: return null

        val typeRaw = m.str("ModificationType")
        val type = when (typeRaw?.lowercase()) {
            "mod" -> ModificationType.MOD
            "addon" -> ModificationType.ADDON
            "patch" -> ModificationType.PATCH
            "advertising" -> ModificationType.ADVERTISING
            "executable" -> ModificationType.EXECUTABLE
            else -> ModificationType.MOD // manifests for a plain mod commonly omit this field
        }

        return ModManifest(
            modificationType = type,
            name = name,
            version = m.str("Version"),
            simpleDownloadLink = m.str("SimpleDownloadLink"),
            uiImageSourceLink = m.str("UIImageSourceLink", "UiImageSourceLink", "ImageSourceLink"),
            discordLink = m.str("DiscordLink"),
            modDbLink = m.str("ModDBLink", "ModDbLink", "ModdbLink"),
            newsLink = m.str("NewsLink"),
            dependenceName = m.str("DependenceName"),
            s3HostLink = m.str("S3HostLink"),
            s3BucketName = m.str("S3BucketName"),
            s3FolderName = m.str("S3FolderName"),
            s3HostPublicKey = m.str("S3HostPublicKey"),
            s3HostSecretKey = m.str("S3HostSecretKey"),
            networkInfo = m.str("NetworkInfo"),
            deprecated = m.bool("Deprecated"),
            supportLink = m.str("SupportLink"),
            exceptionNames = m.stringList("ExceptionNames"),
            additionalFileNames = m.stringList("AdditionalFileNames"),
            executableFileName = m.str("ExecutableFileName"),
            replacesOriginalGameFile = m.bool("ReplacesOriginalGameFile"),
            replacesOriginalWbFile = m.bool("ReplacesOriginalWBFile", "ReplacesOriginalWbFile"),
            sourceUrl = sourceUrl,
        )
    }
}
