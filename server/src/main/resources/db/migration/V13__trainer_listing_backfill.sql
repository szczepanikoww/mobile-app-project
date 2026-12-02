-- Trainers registered before the account flow created their catalogue data had no public listing (so clients could
-- not find them under "Znajdź trenera") and no cancellation policy (so no booking request could be made). Saving
-- the profile also failed for them, because the listing insert lacked the NOT NULL display_name.
--
-- From now on IdentityService creates both at registration (TrainerListingWrites.provisionTrainer). This backfills
-- the same for existing trainers: a public listing under the account name and the Standard preset as policy v1
-- (24 h before: 50 %, 12 h before: 100 %, no-show 100 %, 15 min grace, 1 free late cancellation a month).

INSERT INTO catalogue.trainer_listing (trainer_id, headline, specialties, is_public, display_name, search_text, goals)
SELECT tp.user_id, '', '{}', true, u.display_name, lower(u.display_name), '{}'
FROM identity.trainer_profile tp
JOIN identity.app_user u ON u.id = tp.user_id
WHERE u.deleted_at IS NULL
  AND NOT EXISTS (SELECT 1 FROM catalogue.trainer_listing l WHERE l.trainer_id = tp.user_id);

WITH missing AS (
    SELECT tp.user_id AS trainer_id, gen_random_uuid() AS policy_id
    FROM identity.trainer_profile tp
    WHERE NOT EXISTS (SELECT 1 FROM catalogue.policy_version p WHERE p.trainer_id = tp.user_id)
), versions AS (
    INSERT INTO catalogue.policy_version (id, trainer_id, version, no_show_percent, grace_minutes, free_late_cancellations)
    SELECT policy_id, trainer_id, 1, 100, 15, 1 FROM missing
    RETURNING id
)
INSERT INTO catalogue.policy_tier (policy_version_id, hours_before, fee_percent)
SELECT id, tier.hours_before, tier.fee_percent
FROM versions CROSS JOIN (VALUES (24, 50), (12, 100)) AS tier (hours_before, fee_percent);
