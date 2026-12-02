package com.trainingapp.server.catalogue

import com.trainingapp.contract.policy.PolicyPreset
import com.trainingapp.contract.policy.PolicyPresets
import com.trainingapp.contract.text.SearchText
import com.trainingapp.server.common.Ids
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

/**
 * Catalogue writes made on behalf of other modules: a new trainer's public listing and first cancellation policy,
 * and the listing's name and search text when the trainer renames. Without a listing a trainer never appears in the
 * public catalogue and cannot be booked; without a policy version no booking request can be accepted.
 */
object TrainerListingWrites {

    /**
     * Called when a trainer account is created. The listing is public at once, so clients find the trainer under
     * "Znajdź trenera"; the trainer can hide it in the profile. The first policy is the app's Standard preset, which
     * the trainer can change in the policy editor (a new version, as always). Idempotent.
     */
    fun JdbcTransaction.provisionTrainer(trainerId: Uuid, displayName: String) {
        TrainerListings.insertIgnore {
            it[TrainerListings.trainerId] = trainerId
            it[headline] = ""
            it[bio] = null
            it[specialties] = emptyList()
            it[isPublic] = true
            it[TrainerListings.displayName] = displayName
            it[searchText] = SearchText.normalize(displayName)
            it[goals] = emptyList()
        }
        val hasPolicy = PolicyVersions.selectAll().where { PolicyVersions.trainerId eq trainerId }.any()
        if (!hasPolicy) {
            val rules = PolicyPresets.rules(PolicyPreset.Standard)
            val policyId = Ids.v7()
            PolicyVersions.insert {
                it[id] = policyId
                it[PolicyVersions.trainerId] = trainerId
                it[version] = 1
                it[noShowPercent] = rules.noShowPercent
                it[graceMinutes] = rules.graceMinutes
                it[freeLateCancellations] = rules.freeLateCancellationsPerMonth
                it[lateRescheduleIsCancel] = true
                it[cashFeeMode] = "ADD_TO_NEXT_SESSION"
                it[packageFeeMode] = "USE_CREDIT"
            }
            rules.sortedTiers.forEach { tier ->
                PolicyTiers.insert {
                    it[policyVersionId] = policyId
                    it[hoursBefore] = tier.hoursBefore
                    it[feePercent] = tier.feePercent
                }
            }
        }
        refreshTrainerSearchText(trainerId)
    }

    /** Keeps the public name in step with the account name. A trainer without a listing is left alone. */
    fun JdbcTransaction.renameTrainer(trainerId: Uuid, displayName: String) {
        TrainerListings.update({ TrainerListings.trainerId eq trainerId }) { it[TrainerListings.displayName] = displayName }
        refreshTrainerSearchText(trainerId)
    }

    /** Recomputes the folded search text of a listing from its name, headline, specialties, gyms and districts. */
    fun JdbcTransaction.refreshTrainerSearchText(trainerId: Uuid) {
        val listing = TrainerListings.selectAll().where { TrainerListings.trainerId eq trainerId }.singleOrNull() ?: return
        val gyms = (TrainerGyms innerJoin Gyms).selectAll().where { TrainerGyms.trainerId eq trainerId }
            .flatMap { listOfNotNull(it[Gyms.name], it[Gyms.district]) }
        val text = SearchText.normalize(
            (listOf(listing[TrainerListings.displayName], listing[TrainerListings.headline]) + listing[TrainerListings.specialties] + gyms).joinToString(" "),
        )
        TrainerListings.update({ TrainerListings.trainerId eq trainerId }) { it[searchText] = text }
    }
}
