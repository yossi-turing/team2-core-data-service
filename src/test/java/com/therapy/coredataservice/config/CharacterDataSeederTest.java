package com.therapy.coredataservice.config;

import com.therapy.coredataservice.entity.AnimationTrigger;
import com.therapy.coredataservice.entity.CharacterEntity;
import com.therapy.coredataservice.repository.AnimationTriggerRepository;
import com.therapy.coredataservice.repository.CharacterRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:character_seeder_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class CharacterDataSeederTest {

    private static final List<String> EXPECTED_ANIMATION_IDS = List.of(
            "idle",
            "listen",
            "think",
            "wave",
            "talk_warm",
            "talk_happy",
            "talk_curious",
            "talk_calm",
            "clap",
            "hug_gesture"
    );

    @Autowired
    private CharacterDataSeeder characterDataSeeder;

    @Autowired
    private CharacterRepository characterRepository;

    @Autowired
    private AnimationTriggerRepository animationTriggerRepository;

    @Test
    void shouldSeedTenOfficialLowercaseAnimationTriggersOnStartup() {
        List<AnimationTrigger> triggers = animationTriggerRepository.findAll();

        assertThat(triggers).hasSize(EXPECTED_ANIMATION_IDS.size());
        assertThat(triggers)
                .extracting(AnimationTrigger::getAnimationTriggerId)
                .containsExactlyInAnyOrderElementsOf(EXPECTED_ANIMATION_IDS);
        assertThat(triggers).allSatisfy(trigger -> {
            assertThat(trigger.getDisplayName()).isNotBlank();
            assertThat(trigger.getAiUsageDescription()).isNotBlank();
        });
    }

    @Test
    void shouldSeedDefaultCharactersWithLowercaseAnimationsOnStartup() {
        List<CharacterEntity> characters = characterRepository.findAll();

        assertThat(characters)
                .extracting(CharacterEntity::getId)
                .containsExactlyInAnyOrder("char_astro", "char_rex", "char_leo");

        CharacterEntity astro = characterRepository.findById("char_astro").orElseThrow();
        assertThat(astro.getName()).isEqualTo("אסטרו החוקר מהחלל");
        assertThat(astro.getDescription()).isNotBlank();
        assertThat(astro.getPersonalityProfilePrompt()).isNotBlank();
        assertThat(astro.getVoiceConfigId()).isEqualTo("voice_astro_he_01");
        assertThat(astro.getUnityModelAssetId()).isEqualTo("Astro3DModel");
        assertThat(astro.getAvatarUrl()).isEqualTo("https://cdn.example.com/characters/char_astro.png");
        assertThat(astro.getAvailableAnimations())
                .extracting(AnimationTrigger::getAnimationTriggerId)
                .containsExactlyInAnyOrderElementsOf(EXPECTED_ANIMATION_IDS);

        CharacterEntity rex = characterRepository.findById("char_rex").orElseThrow();
        assertThat(rex.getAvatarUrl()).isEqualTo("https://cdn.example.com/characters/char_rex.png");

        CharacterEntity leo = characterRepository.findById("char_leo").orElseThrow();
        assertThat(leo.getAvatarUrl()).isEqualTo("https://cdn.example.com/characters/char_leo.png");
    }

    @Test
    void shouldBeIdempotentWhenRunMultipleTimes() {
        long initialCharacterCount = characterRepository.count();
        long initialAnimationCount = animationTriggerRepository.count();

        characterDataSeeder.run();
        characterDataSeeder.run();

        assertThat(characterRepository.count()).isEqualTo(initialCharacterCount);
        assertThat(animationTriggerRepository.count()).isEqualTo(initialAnimationCount);
    }

    @Test
    void shouldSyncExistingDbFromLegacyUppercaseAnimationsToTenLowercaseAnimations() {
        AnimationTrigger legacyWave = animationTriggerRepository.save(
                new AnimationTrigger("WAVE_HELLO", "נפנוף לשלום", "legacy"));
        AnimationTrigger legacyListen = animationTriggerRepository.save(
                new AnimationTrigger("IDLE_LISTEN", "הקשבה", "legacy"));

        CharacterEntity astro = characterRepository.findById("char_astro").orElseThrow();
        astro.setAvailableAnimations(List.of(legacyWave, legacyListen));
        characterRepository.saveAndFlush(astro);

        characterDataSeeder.run();

        assertThat(animationTriggerRepository.findAll())
                .extracting(AnimationTrigger::getAnimationTriggerId)
                .containsExactlyInAnyOrderElementsOf(EXPECTED_ANIMATION_IDS);
        assertThat(characterRepository.findById("char_astro").orElseThrow().getAvailableAnimations())
                .extracting(AnimationTrigger::getAnimationTriggerId)
                .containsExactlyInAnyOrderElementsOf(EXPECTED_ANIMATION_IDS);
    }

    @Test
    void shouldBackfillMissingAvatarUrlWithoutOverwritingCustomAvatarUrl() {
        CharacterEntity astro = characterRepository.findById("char_astro").orElseThrow();
        astro.setAvatarUrl(null);
        CharacterEntity rex = characterRepository.findById("char_rex").orElseThrow();
        String originalRexAvatar = rex.getAvatarUrl();
        rex.setAvatarUrl("https://custom.cdn.example.com/rex-v2.png");
        characterRepository.saveAll(List.of(astro, rex));

        try {
            characterDataSeeder.run();

            assertThat(characterRepository.findById("char_astro").orElseThrow().getAvatarUrl())
                    .isEqualTo("https://cdn.example.com/characters/char_astro.png");
            assertThat(characterRepository.findById("char_rex").orElseThrow().getAvatarUrl())
                    .isEqualTo("https://custom.cdn.example.com/rex-v2.png");
        } finally {
            CharacterEntity resetRex = characterRepository.findById("char_rex").orElseThrow();
            resetRex.setAvatarUrl(originalRexAvatar);
            characterRepository.save(resetRex);
        }
    }

    @Test
    void shouldSeedCharactersWhenAnimationsAlreadyExistInDb() {
        characterRepository.deleteAll();
        assertThat(characterRepository.count()).isZero();
        assertThat(animationTriggerRepository.count()).isEqualTo(EXPECTED_ANIMATION_IDS.size());

        characterDataSeeder.run();

        assertThat(characterRepository.count()).isEqualTo(3);
        assertThat(animationTriggerRepository.count()).isEqualTo(EXPECTED_ANIMATION_IDS.size());
        CharacterEntity astro = characterRepository.findById("char_astro").orElseThrow();
        assertThat(astro.getAvatarUrl()).isEqualTo("https://cdn.example.com/characters/char_astro.png");
        assertThat(astro.getAvailableAnimations()).hasSize(EXPECTED_ANIMATION_IDS.size());
    }
}
