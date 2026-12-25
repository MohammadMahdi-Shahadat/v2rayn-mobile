package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.Utils

/** Finds the profiles that a group, a chain or a subscription refers to. */
object CoreConfigContextBuilder {

    fun policyGroupMembers(group: ProfileItem): List<ProfileEntry> {
        val filter = group.policyGroupFilter?.takeIf { it.isNotBlank() }
        val pattern = filter?.let { runCatching { Regex(it) }.getOrNull() }
        return MmkvManager.decodeAllServerList().asSequence()
            .mapNotNull { id -> MmkvManager.decodeServerConfig(id)?.let { ProfileEntry(id, it) } }
            .filter { group.policyGroupSubscriptionId.isNullOrBlank() || it.profile.subscriptionId == group.policyGroupSubscriptionId }
            .filter { filter == null || (pattern?.containsMatchIn(it.profile.remarks) ?: it.profile.remarks.contains(filter)) }
            .filter(::isUsableHop)
            .toList()
    }

    /** In the order of the traffic: the first one is dialed first. */
    fun proxyChainMembers(chain: ProfileItem): List<ProfileEntry> =
        chain.proxyChainProfileList.orEmpty().mapNotNull(SettingsManager::getProfileEntryViaRemarks).filter(::isUsableHop)

    /** The optional servers in front of and behind every server of a subscription. */
    fun subscriptionNeighbors(profile: ProfileItem): Pair<ProfileEntry?, ProfileEntry?> {
        if (profile.subscriptionId.isEmpty()) return null to null
        val subscription = MmkvManager.decodeSubscription(profile.subscriptionId) ?: return null to null
        return SettingsManager.getProfileEntryViaRemarks(subscription.prevProfile)?.takeIf(::isUsableHop) to
            SettingsManager.getProfileEntryViaRemarks(subscription.nextProfile)?.takeIf(::isUsableHop)
    }

    private fun isUsableHop(entry: ProfileEntry): Boolean {
        val server = entry.profile.server
        return !entry.profile.configType.isComplexType() && !server.isNullOrEmpty()
            && (Utils.isPureIpAddress(server) || Utils.isValidUrl(server))
    }
}
