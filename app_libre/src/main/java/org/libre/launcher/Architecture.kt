package org.libre.launcher

import android.os.Build

/**
 * Utility helpers for inspecting the device CPU architecture and address space limits.
 */
object Architecture {
    const val UNSUPPORTED_ARCH = -1
    const val ARCH_ARM64 = 0x1
    const val ARCH_ARM = 0x2
    const val ARCH_X86 = 0x4
    const val ARCH_X86_64 = 0x8

    // On both 32-bit ARM and x86, the top 1 GiB is reserved for kernel use.
    const val ADDRESS_SPACE_LIMIT_32_BIT = 0xbfffffffL
    const val ADDRESS_SPACE_LIMIT_64_BIT = 0x7fffffffffL

    @JvmStatic
    fun getAddressSpaceLimit(): Long =
        if (is64BitsDevice()) ADDRESS_SPACE_LIMIT_64_BIT else ADDRESS_SPACE_LIMIT_32_BIT

    @JvmStatic
    fun is64BitsDevice(): Boolean = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    @JvmStatic
    fun is32BitsDevice(): Boolean = !is64BitsDevice()

    @JvmStatic
    fun getDeviceArchitecture(): Int {
        if (isx86Device()) {
            return if (is64BitsDevice()) ARCH_X86_64 else ARCH_X86
        }
        return if (is64BitsDevice()) ARCH_ARM64 else ARCH_ARM
    }

    @JvmStatic
    fun isx86Device(): Boolean {
        val abis = if (is64BitsDevice()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val comparedArch = if (is64BitsDevice()) ARCH_X86_64 else ARCH_X86
        return abis.any { archAsInt(it) == comparedArch }
    }

    @JvmStatic
    fun archAsInt(arch: String): Int {
        val normalized = arch.lowercase().trim().replace(" ", "")
        return when {
            normalized.contains("arm64") || normalized == "aarch64" -> ARCH_ARM64
            normalized.contains("arm") || normalized == "aarch32" -> ARCH_ARM
            normalized.contains("x86_64") || normalized.contains("amd64") -> ARCH_X86_64
            normalized.contains("x86") || (normalized.startsWith("i") && normalized.endsWith("86")) -> ARCH_X86
            else -> UNSUPPORTED_ARCH
        }
    }

    @JvmStatic
    fun archAsString(arch: Int): String = when (arch) {
        ARCH_ARM64 -> "arm64"
        ARCH_ARM -> "arm"
        ARCH_X86_64 -> "x86_64"
        ARCH_X86 -> "x86"
        else -> "UNSUPPORTED_ARCH"
    }
}
