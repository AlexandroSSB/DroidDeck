package com.droiddeck.launcher.core

import com.droiddeck.launcher.R

object WindowsTranslator {
    const val FEX = "fex"
    const val ARMOR = "armor"
    const val DEFAULT = FEX

    val all = listOf(FEX, ARMOR)

    fun normalize(value: String?): String = when (value?.trim()?.lowercase()) {
        ARMOR -> ARMOR
        else -> FEX
    }

    fun validOverride(value: String?): String? = when (value?.trim()?.lowercase()) {
        FEX -> FEX
        ARMOR -> ARMOR
        else -> null
    }

    fun labelRes(id: String): Int = when (normalize(id)) {
        ARMOR -> R.string.translator_armor_label
        else -> R.string.translator_fex_label
    }
}
