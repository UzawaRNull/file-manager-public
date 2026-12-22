package dev.filemanager.downloadprobe

/** ZIP paths are interpreted as relative paths only, on every supported storage provider. */
internal object ArchivePaths {
    fun segments(name: String): List<String> {
        require(name.isNotBlank() && !name.startsWith('/') && !name.contains('\\') && !name.contains('\u0000')) { "ZIP 包含不安全路径" }
        val parts = name.trimEnd('/').split('/')
        require(parts.none { it.isBlank() || it == "." || it == ".." || it.contains(':') }) { "ZIP 包含不安全路径" }
        parts.forEach(FileRepository::validateName)
        return parts
    }
}
