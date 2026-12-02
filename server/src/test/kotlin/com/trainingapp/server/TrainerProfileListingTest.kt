package com.trainingapp.server

import com.trainingapp.contract.api.SaveTrainerProfileRequest
import com.trainingapp.contract.api.TrainerProfileDto
import io.ktor.client.call.body
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrainerProfileListingTest {

    /**
     * A trainer registered before listings were created at sign-up has none. Saving the profile used to fail on the
     * NOT NULL display_name; now it creates the public listing (and a first policy when missing).
     */
    @Test
    fun `saving the profile of a trainer without a listing creates a public one`() = apiTest {
        TrainerTestDatabase.exec("DELETE FROM catalogue.trainer_gym WHERE trainer_id = '${Seed.TRAINER}'")
        TrainerTestDatabase.exec("DELETE FROM catalogue.trainer_listing WHERE trainer_id = '${Seed.TRAINER}'")
        val trainer = signedIn("demo-trainer")

        val response = trainer.put("/api/v1/trainer/profile") {
            setBody(SaveTrainerProfileRequest(displayName = "Michał Ponownie", headline = "Siła", isPublic = true, sessionBufferMinutes = 15))
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.body<TrainerProfileDto>().isPublic)
        assertEquals(
            1L,
            TrainerTestDatabase.count(
                "SELECT count(*) FROM catalogue.trainer_listing WHERE trainer_id = '${Seed.TRAINER}' " +
                    "AND display_name = 'Michał Ponownie' AND is_public AND search_text LIKE '%michal ponownie%'",
            ),
        )
        assertTrue(TrainerTestDatabase.count("SELECT count(*) FROM catalogue.policy_version WHERE trainer_id = '${Seed.TRAINER}'") >= 1)
    }
}
