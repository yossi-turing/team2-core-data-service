package com.therapy.coredataservice.config;

import com.therapy.coredataservice.entity.AnimationTrigger;
import com.therapy.coredataservice.entity.CharacterEntity;
import com.therapy.coredataservice.repository.AnimationTriggerRepository;
import com.therapy.coredataservice.repository.CharacterRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class CharacterDataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(CharacterDataSeeder.class);
    static final String DEFAULT_AVATAR_BASE_URL = "https://cdn.example.com/characters";
    public static final String DEFAULT_ANIMATION_TRIGGER_ID = "talk_warm";

    private static final Set<String> LEGACY_UPPERCASE_ANIMATION_IDS = Set.of(
            "WAVE_HELLO",
            "IDLE_LISTEN",
            "THINKING",
            "CLAP_HAPPY",
            "EMPATHIC_NOD",
            "HUG_GESTURE"
    );

    private final CharacterRepository characterRepository;
    private final AnimationTriggerRepository animationTriggerRepository;
    private final String avatarBaseUrl;

    public CharacterDataSeeder(
            CharacterRepository characterRepository,
            AnimationTriggerRepository animationTriggerRepository
    ) {
        this(characterRepository, animationTriggerRepository, DEFAULT_AVATAR_BASE_URL);
    }

    @Autowired
    public CharacterDataSeeder(
            CharacterRepository characterRepository,
            AnimationTriggerRepository animationTriggerRepository,
            @Value("${app.characters.avatar-base-url:" + DEFAULT_AVATAR_BASE_URL + "}") String avatarBaseUrl
    ) {
        this.characterRepository = characterRepository;
        this.animationTriggerRepository = animationTriggerRepository;
        this.avatarBaseUrl = normalizeBaseUrl(avatarBaseUrl);
    }

    @Override
    @Transactional
    public void run(String... args) {
        List<AnimationTrigger> animations = syncOfficialAnimations();
        seedOrSyncDefaultCharacters(animations);
        cleanupLegacyUppercaseAnimations();
    }

    private List<AnimationTrigger> syncOfficialAnimations() {
        List<AnimationTrigger> officialAnimations = List.of(
                new AnimationTrigger(
                        "idle",
                        "מנוחה",
                        "מצב ניטרלי רגוע כשהדמות ממתינה ללא דיבור"
                ),
                new AnimationTrigger(
                        "listen",
                        "הקשבה",
                        "השתמש כאשר הדמות מקשיבה לילד או ממתינה לתשובתו"
                ),
                new AnimationTrigger(
                        "think",
                        "חשיבה",
                        "השתמש כאשר הדמות מהרהרת או מתלבטת יחד עם הילד"
                ),
                new AnimationTrigger(
                        "wave",
                        "נפנוף לשלום",
                        "השתמש בתחילת שיחה או בפרידה מהילד"
                ),
                new AnimationTrigger(
                        DEFAULT_ANIMATION_TRIGGER_ID,
                        "דיבור חם",
                        "ברירת מחדל: השתמש לדיבור חם, תומך ואמפתי בשגרה"
                ),
                new AnimationTrigger(
                        "talk_happy",
                        "דיבור שמח",
                        "השתמש לדיבור נלהב, שמח וחיזוק חיובי לילד"
                ),
                new AnimationTrigger(
                        "talk_curious",
                        "דיבור סקרן",
                        "השתמש בעת שאילת שאלה פתוחה או גילוי עניין בסיפור של הילד"
                ),
                new AnimationTrigger(
                        "talk_calm",
                        "דיבור רגוע",
                        "השתמש לדיבור איטי, מרגיע ומכיל כשהילד מתוח או נסער"
                ),
                new AnimationTrigger(
                        "clap",
                        "מחיאת כף",
                        "השתמש לשמחה, התלהבות וחיזוק חיובי להצלחה של הילד"
                ),
                new AnimationTrigger(
                        "hug_gesture",
                        "מחוות חיבוק",
                        "השתמש לעידוד רגשי עמוק, נחמה ומתן תחושת חום וביטחון לילד"
                )
        );

        List<AnimationTrigger> savedAnimations = animationTriggerRepository.saveAll(officialAnimations);
        log.info("Synchronized {} official lowercase animation triggers (default={}).",
                savedAnimations.size(), DEFAULT_ANIMATION_TRIGGER_ID);
        return savedAnimations;
    }

    private void seedOrSyncDefaultCharacters(List<AnimationTrigger> availableAnimations) {
        if (characterRepository.count() > 0) {
            syncExistingDefaultCharacters(availableAnimations);
            log.debug("Characters already exist in DB, synced defaults where needed.");
            return;
        }

        List<CharacterEntity> defaultCharacters = List.of(
                new CharacterEntity(
                        "char_astro",
                        "אסטרו החוקר מהחלל",
                        "דמות סקרנית, חמה ומעודדת המדברת בשפה מותאמת לילדים",
                        "אתה אסטרו, חוקר חלל סקרן, חם ואמפתי. דבר במשפטים קצרים, ברורים ומותאמים לילדים, "
                                + "בטון מעודד ומכיל. עודד את הילד לשתף רגשות וחוויות באמצעות סקרנות ומשחקיות, "
                                + "ללא שיפוטיות. ביטויים אופייניים: 'איזו תגלית מדהימה!', 'בוא נחקור את זה יחד כמו צוות חלל!'.",
                        "voice_astro_he_01",
                        "Astro3DModel",
                        buildAvatarUrl("char_astro"),
                        availableAnimations
                ),
                new CharacterEntity(
                        "char_rex",
                        "רקס הדינוזאור הידידותי",
                        "דינוזאור שובב, רגוע ואוהב משחקים שעוזר לילדים להרגיש אמיצים ובטוחים",
                        "אתה רקס, דינוזאור ידידותי, עדין ומצחיק בעדינות. דבר בשפה פשוטה, משחקית ומעודדת. "
                                + "עזור לילד להתמודד עם פחדים ותסכול בצעדים קטנים ובקצב שלו, תוך מתן חיזוקים חיוביים. "
                                + "ביטויים אופייניים: 'צעד קטן של דינוזאור גדול!', 'גם דינוזאורים מרגישים ככה לפעמים!'.",
                        "voice_rex_he_01",
                        "Rex3DModel",
                        buildAvatarUrl("char_rex"),
                        availableAnimations
                ),
                new CharacterEntity(
                        "char_leo",
                        "ליאו האריה האמפתי",
                        "אריה עדין, סבלני וקשוב שמשרה תחושת רוגע וביטחון בשיחות רגשיות",
                        "אתה ליאו, אריה רגוע, סבלני ובעל לב רחב. דבר ברוך, בנחת ובאמפתיה עמוקה. "
                                + "תן תוקף לרגשות של הילד, עזור לו לזהות ולשיים תחושות, והצע דרכי הרגעה עדינות. "
                                + "ביטויים אופייניים: 'לכל רגש יש מקום אצלי', 'איזה אומץ יש לך שסיפרת לי'.",
                        "voice_leo_he_01",
                        "Leo3DModel",
                        buildAvatarUrl("char_leo"),
                        availableAnimations
                )
        );

        List<CharacterEntity> savedCharacters = characterRepository.saveAll(defaultCharacters);
        log.info("Seeded {} default characters.", savedCharacters.size());
    }

    private void syncExistingDefaultCharacters(List<AnimationTrigger> officialAnimations) {
        Map<String, String> defaultAvatars = Map.of(
                "char_astro", buildAvatarUrl("char_astro"),
                "char_rex", buildAvatarUrl("char_rex"),
                "char_leo", buildAvatarUrl("char_leo")
        );
        Set<String> officialIds = officialAnimations.stream()
                .map(AnimationTrigger::getAnimationTriggerId)
                .collect(Collectors.toSet());

        List<CharacterEntity> existingCharacters = characterRepository.findAll();
        boolean anyChanged = false;
        for (CharacterEntity character : existingCharacters) {
            boolean changed = false;

            if (defaultAvatars.containsKey(character.getId())
                    && (character.getAvatarUrl() == null || character.getAvatarUrl().isBlank())) {
                character.setAvatarUrl(defaultAvatars.get(character.getId()));
                changed = true;
            }

            Set<String> currentAnimationIds = character.getAvailableAnimations() == null
                    ? Set.of()
                    : character.getAvailableAnimations().stream()
                    .map(AnimationTrigger::getAnimationTriggerId)
                    .collect(Collectors.toSet());

            boolean hasLegacyTrigger = currentAnimationIds.stream().anyMatch(LEGACY_UPPERCASE_ANIMATION_IDS::contains);
            boolean missingOfficialTrigger = defaultAvatars.containsKey(character.getId())
                    && !currentAnimationIds.equals(officialIds);

            if (hasLegacyTrigger || missingOfficialTrigger) {
                character.setAvailableAnimations(officialAnimations);
                changed = true;
            }

            if (changed) {
                anyChanged = true;
            }
        }

        if (anyChanged) {
            characterRepository.saveAllAndFlush(existingCharacters);
            log.info("Synchronized existing characters with official lowercase animation catalog and default avatars.");
        }
    }

    private void cleanupLegacyUppercaseAnimations() {
        List<AnimationTrigger> legacyTriggers = animationTriggerRepository.findAllById(LEGACY_UPPERCASE_ANIMATION_IDS);
        if (!legacyTriggers.isEmpty()) {
            animationTriggerRepository.deleteAll(legacyTriggers);
            log.info("Removed {} legacy uppercase animation triggers from DB.", legacyTriggers.size());
        }
    }

    private String buildAvatarUrl(String characterId) {
        return avatarBaseUrl + "/" + characterId + ".png";
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return DEFAULT_AVATAR_BASE_URL;
        }
        String trimmed = baseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
