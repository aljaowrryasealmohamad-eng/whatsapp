package com.alaseelpro.amani.windows

import com.google.gson.Gson
import java.nio.file.Files
import java.nio.file.Path

internal data class WindowsTaxExtras(
    val isPriceTaxInclusive: Boolean = false,
    val sellerVatNumber: String = ""
)

internal object WindowsExtendedSettings {
    private val gson = Gson()

    private fun file(role: String = RoleConfig.APP_ROLE): Path {
        val suffix = if (role == "branchPos") "branch" else "main"
        val folder = Path.of(System.getProperty("user.home"), "Documents", "ArjwanAlkhair")
        Files.createDirectories(folder)
        return folder.resolve("windows-settings-$suffix.json")
    }

    fun read(role: String = RoleConfig.APP_ROLE): WindowsTaxExtras {
        val path = file(role)
        if (!Files.isRegularFile(path)) return WindowsTaxExtras()
        return runCatching { gson.fromJson(Files.readString(path), WindowsTaxExtras::class.java) }
            .getOrNull() ?: WindowsTaxExtras()
    }

    fun write(extras: WindowsTaxExtras, role: String = RoleConfig.APP_ROLE) {
        val target = file(role)
        val temporary = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.writeString(temporary, gson.toJson(extras))
        runCatching {
            Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }.getOrElse {
            Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
