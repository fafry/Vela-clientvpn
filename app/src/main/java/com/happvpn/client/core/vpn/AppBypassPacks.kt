package com.happvpn.client.core.vpn

/**
 * Pure-JVM descriptor of an installed app for split-tunneling pack logic.
 */
data class InstalledAppDescriptor(
    val packageName: String,
    val isSystem: Boolean,
)

val RU_BANKS_PACKAGES: Set<String> = setOf(
    "ru.sberbankmobile",
    "com.idamob.tinkoff.android",
    "ru.alfabank.mobile.android",
    "ru.vtb24.mobilebanking.android",
    "ru.ozon.fintech.finance",
    "com.yandex.bank",
    "ru.raiffeisennews",
    "ru.gazprombank.android.mobilebank.app",
    "ru.sovcomcard.halva.v1",
    "logo.com.mbanking",
    "ru.mts.money",
    "ru.letobank.Prometheus",
    "ru.nspk.mirpay",
    "ru.nspk.sbpay",
    "com.openbank",
    "ru.rosbank.android.beta",
)

val RU_SERVICES_PACKAGES: Set<String> = setOf(
    "ru.rostel",
    "com.wildberries.ru",
    "ru.ozon.app.android",
    "ru.yandex.taxi",
    "ru.yandex.yandexmaps",
    "ru.yandex.music",
    "ru.beru.android",
    "com.yandex.browser",
    "com.vkontakte.android",
    "ru.dublgis.dgismobile",
    "com.avito.android",
    "ru.kinopoisk",
    "com.octopod.russianpost.client.android",
    "com.cdek.app",
    "ru.pyaterochka.app.browser",
    "ru.tander.magnit",
    "ru.samokat.app",
    "com.instamart.android",
    "ru.mts.mymts",
    "ru.megafon.mlk",
    "ru.beeline.services",
    "ru.tele2.mytele2",
)

/** Browsers and Google services that stay outside the auto-bypass system pack. */
val SYSTEM_PACK_EXCLUDED_PACKAGES: Set<String> = setOf(
    "com.android.chrome",
    "com.google.android.youtube",
    "com.google.android.apps.bard",
    "com.google.android.googlequicksearchbox",
)

enum class BypassPackId(val title: String) {
    RU_BANKS("Банки РФ"),
    RU_SERVICES("Сервисы и маркетплейсы РФ"),
    SYSTEM_APPS("Системные приложения"),
}

object AppBypassPacks {

    fun installedPackagesForPack(
        packId: BypassPackId,
        installedApps: List<InstalledAppDescriptor>,
    ): Set<String> {
        val installedNames = installedApps.map { it.packageName }.toSet()
        return when (packId) {
            BypassPackId.RU_BANKS -> installedNames intersect RU_BANKS_PACKAGES
            BypassPackId.RU_SERVICES -> installedNames intersect RU_SERVICES_PACKAGES
            BypassPackId.SYSTEM_APPS -> installedApps
                .asSequence()
                .filter { it.isSystem && it.packageName !in SYSTEM_PACK_EXCLUDED_PACKAGES }
                .map { it.packageName }
                .toSet()
        }
    }

    fun selectedCountInPack(
        packInstalled: Set<String>,
        currentSelected: Set<String>,
    ): Pair<Int, Int> {
        if (packInstalled.isEmpty()) return 0 to 0
        val count = packInstalled.count { it in currentSelected }
        return count to packInstalled.size
    }

    fun togglePackSelection(
        currentSelected: Set<String>,
        packInstalled: Set<String>,
    ): Set<String> {
        if (packInstalled.isEmpty()) return currentSelected
        val allSelected = packInstalled.all { it in currentSelected }
        return if (allSelected) {
            currentSelected - packInstalled
        } else {
            currentSelected + packInstalled
        }
    }
}
