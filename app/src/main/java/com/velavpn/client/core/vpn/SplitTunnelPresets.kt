package com.velavpn.client.core.vpn

/**
 * Pure presets helper for Split Tunneling 2.0.
 * Applying a preset only adds packages that are actually installed on the device
 * and avoids duplicating already selected packages.
 */
object SplitTunnelPresets {

    val RU_GOV_PACKAGES: Set<String> = setOf(
        "ru.rostel", // Госуслуги
        "ru.gosuslugi.culture",
        "ru.gosuslugi.auto",
        "ru.nalog.lkfl", // Личный кабинет ФНС
        "ru.nalog.selfemployed", // Мой налог
        "ru.mos.app", // Мой id / Мос.ру
        "ru.mos.parking",
        "ru.russianpost.client.android",
        "com.octopod.russianpost.client.android",
        "ru.sberbank.gosuslugi",
    )

    val RU_BANKS_AND_GOV_PACKAGES: Set<String> = RU_BANKS_PACKAGES + RU_GOV_PACKAGES

    const val PRESET_RU_BANKS_GOV_TITLE = "Банки и госсервисы РФ"

    data class ApplyResult(
        val selectedPackages: Set<String>,
        val addedCount: Int,
        val matchedInstalledCount: Int,
    )

    fun resolveInstalled(
        presetPackages: Set<String>,
        installedPackages: Set<String>,
    ): Set<String> = presetPackages intersect installedPackages

    fun applyPreset(
        currentSelected: Set<String>,
        presetPackages: Set<String>,
        installedPackages: Set<String>,
    ): ApplyResult {
        val matched = resolveInstalled(presetPackages, installedPackages)
        val newlyAdded = matched - currentSelected
        return ApplyResult(
            selectedPackages = currentSelected + matched,
            addedCount = newlyAdded.size,
            matchedInstalledCount = matched.size,
        )
    }

    fun applyRuBanksAndGov(
        currentSelected: Set<String>,
        installedPackages: Set<String>,
    ): ApplyResult = applyPreset(
        currentSelected = currentSelected,
        presetPackages = RU_BANKS_AND_GOV_PACKAGES,
        installedPackages = installedPackages,
    )

    fun clearAll(): Set<String> = emptySet()
}
