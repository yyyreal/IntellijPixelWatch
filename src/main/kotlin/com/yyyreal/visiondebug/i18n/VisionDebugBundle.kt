package com.yyyreal.visiondebug.i18n

import com.intellij.DynamicBundle
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.yyyreal.visiondebug.model.ChannelOrder
import com.yyyreal.visiondebug.model.ColormapType
import com.yyyreal.visiondebug.model.DimLayout
import com.yyyreal.visiondebug.model.NormMode
import com.yyyreal.visiondebug.settings.VisionDebugSettings
import java.text.MessageFormat
import java.util.Locale
import java.util.ResourceBundle

enum class HostIde {
    PYCHARM,
    CLION,
    OTHER
}

enum class UiLanguage(val code: String) {
    AUTO("AUTO"),
    ZH_CN("ZH_CN"),
    EN("EN");

    companion object {
        fun fromCode(code: String?): UiLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: AUTO
    }
}

/**
 * Centralized i18n bundle supporting English and Simplified Chinese,
 * plus host IDE detection (PyCharm vs CLion) for tailored UI copy.
 */
object VisionDebugBundle {

    private const val BUNDLE_NAME = "messages.VisionDebugBundle"

    fun detectHostIde(): HostIde {
        if (ApplicationManager.getApplication() == null) return HostIde.OTHER
        val productCode = runCatching { ApplicationInfo.getInstance().build.productCode }.getOrNull()
        val productName = runCatching { ApplicationNamesInfo.getInstance().productName }.getOrNull()
        return resolveHostIde(productCode, productName)
    }

    internal fun resolveHostIde(productCode: String?, productName: String?): HostIde {
        val code = productCode?.trim()?.uppercase() ?: ""
        if (code == "PY" || code == "PC" || code == "PE" || code == "PCA") return HostIde.PYCHARM
        if (code == "CL" || code == "CLN") return HostIde.CLION

        val name = productName?.trim()?.lowercase() ?: ""
        return when {
            name.contains("pycharm") -> HostIde.PYCHARM
            name.contains("clion") -> HostIde.CLION
            else -> HostIde.OTHER
        }
    }

    private fun resolveLocale(): Locale {
        val configured = runCatching {
            if (ApplicationManager.getApplication() != null) {
                UiLanguage.fromCode(VisionDebugSettings.getInstance().state.uiLanguage)
            } else {
                UiLanguage.AUTO
            }
        }.getOrDefault(UiLanguage.AUTO)

        return when (configured) {
            UiLanguage.ZH_CN -> Locale.SIMPLIFIED_CHINESE
            UiLanguage.EN -> Locale.ENGLISH
            UiLanguage.AUTO -> {
                val ideLocale = runCatching { DynamicBundle.getLocale() }.getOrNull() ?: Locale.getDefault()
                if (ideLocale.language.equals("zh", ignoreCase = true)) {
                    Locale.SIMPLIFIED_CHINESE
                } else {
                    Locale.ENGLISH
                }
            }
        }
    }

    private fun bundle(): ResourceBundle {
        val locale = resolveLocale()
        val targetLocale = if (locale.language.equals("zh", ignoreCase = true)) {
            Locale.SIMPLIFIED_CHINESE
        } else {
            Locale.ROOT
        }
        return ResourceBundle.getBundle(BUNDLE_NAME, targetLocale, VisionDebugBundle::class.java.classLoader)
    }

    fun message(key: String, vararg params: Any): String {
        val pattern = runCatching { bundle().getString(key) }.getOrDefault(key)
        return if (params.isEmpty()) pattern else MessageFormat.format(pattern, *params)
    }

    /**
     * Resolves an IDE-tailored message key (`<baseKey>.pycharm` in PyCharm, `<baseKey>.clion` in CLion,
     * falling back to `<baseKey>` when running in a headless/test environment).
     */
    fun ideMessage(baseKey: String, vararg params: Any): String {
        val suffix = when (detectHostIde()) {
            HostIde.PYCHARM -> ".pycharm"
            HostIde.CLION -> ".clion"
            HostIde.OTHER -> ""
        }
        val b = bundle()
        val key = if (suffix.isNotEmpty() && b.containsKey(baseKey + suffix)) baseKey + suffix else baseKey
        val pattern = runCatching { b.getString(key) }.getOrDefault(baseKey)
        return if (params.isEmpty()) pattern else MessageFormat.format(pattern, *params)
    }

    fun displayName(layout: DimLayout): String = message("enum.layout.${layout.name}")
    fun displayName(order: ChannelOrder): String = message("enum.order.${order.name}")
    fun displayName(norm: NormMode): String = message("enum.norm.${norm.name}")
    fun displayName(cm: ColormapType): String = message("enum.colormap.${cm.name}")
    fun displayName(lang: UiLanguage): String = when (lang) {
        UiLanguage.AUTO -> message("settings.language.auto")
        UiLanguage.ZH_CN -> message("settings.language.zh")
        UiLanguage.EN -> message("settings.language.en")
    }
}
