-- Keep snapshot seeds separate for each world type of the same character.

ALTER TABLE analytics_character_seeded
    ADD COLUMN IF NOT EXISTS world_type TEXT NOT NULL DEFAULT 'main';

ALTER TABLE analytics_character_seeded
    DROP CONSTRAINT IF EXISTS analytics_character_seeded_pkey;

ALTER TABLE analytics_character_seeded
    ADD PRIMARY KEY (character_id, world_type);
