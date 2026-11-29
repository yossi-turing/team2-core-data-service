package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.repository.PatientRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #3 – מוודא שהשדות הרגישים של Patient נשמרים מוצפנים ב-DB ומפוענחים חזרה במדויק,
 * ושמתודות ה-Repository (לפי AGENT_SYNC_CONTRACT.md סעיף 4.2) עובדות עם בידוד בין מטפלים.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class PatientEncryptionJpaTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PatientRepository patientRepository;

    private static Patient hebrewPatient(UUID therapistId) {
        Patient p = new Patient();
        p.setTherapistId(therapistId);
        p.setDisplayAlias("נועם ג׳");
        p.setPersonalDetails("בן שבע, כיתה ב׳, גר בירושלים");
        p.setAge(7);
        p.setEmotionalBackground("חרדה חברתית, נטייה להימנעות ממשחקים קבוצתיים");
        p.setInterestsAndSafeTopics("חלל, דינוזאורים, כדורגל");
        p.setLongTermGoals("לשפר ביטחון עצמי במפגשים חברתיים");
        p.setTherapistNotes("מגיב טוב להומור עדין; להימנע מלחץ ישיר");
        return p;
    }

    @Test
    void sensitiveFieldsAreStoredEncryptedAndReadBackDecrypted() {
        Patient saved = patientRepository.save(hebrewPatient(UUID.randomUUID()));
        entityManager.flush();
        entityManager.clear();

        String rawDetails = jdbcTemplate.queryForObject(
                "SELECT personal_details FROM patients WHERE id = ?", String.class, saved.getId());
        String rawBackground = jdbcTemplate.queryForObject(
                "SELECT emotional_background FROM patients WHERE id = ?", String.class, saved.getId());
        String rawNotes = jdbcTemplate.queryForObject(
                "SELECT therapist_notes FROM patients WHERE id = ?", String.class, saved.getId());

        assertThat(rawDetails).isNotNull().doesNotContain("ירושלים").doesNotContain("כיתה");
        assertThat(rawBackground).isNotNull().doesNotContain("חרדה");
        assertThat(rawNotes).isNotNull().doesNotContain("הומור");

        // non-sensitive field stays in clear text
        Integer rawAge = jdbcTemplate.queryForObject(
                "SELECT age FROM patients WHERE id = ?", Integer.class, saved.getId());
        assertThat(rawAge).isEqualTo(7);

        Patient loaded = patientRepository.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getDisplayAlias()).isEqualTo("נועם ג׳");
        assertThat(loaded.getPersonalDetails()).isEqualTo("בן שבע, כיתה ב׳, גר בירושלים");
        assertThat(loaded.getEmotionalBackground()).isEqualTo("חרדה חברתית, נטייה להימנעות ממשחקים קבוצתיים");
        assertThat(loaded.getInterestsAndSafeTopics()).isEqualTo("חלל, דינוזאורים, כדורגל");
        assertThat(loaded.getLongTermGoals()).isEqualTo("לשפר ביטחון עצמי במפגשים חברתיים");
        assertThat(loaded.getTherapistNotes()).isEqualTo("מגיב טוב להומור עדין; להימנע מלחץ ישיר");
    }

    @Test
    void repositoryQueriesEnforceTenantIsolationAndDecrypt() {
        UUID therapistA = UUID.randomUUID();
        UUID therapistB = UUID.randomUUID();
        Patient a = patientRepository.save(hebrewPatient(therapistA));
        patientRepository.save(hebrewPatient(therapistB));
        entityManager.flush();
        entityManager.clear();

        List<Patient> ofA = patientRepository.findAllByTherapistIdOrderByCreatedAtDesc(therapistA);
        assertThat(ofA).hasSize(1);
        assertThat(ofA.get(0).getTherapistNotes()).isEqualTo("מגיב טוב להומור עדין; להימנע מלחץ ישיר");

        assertThat(patientRepository.findByIdAndTherapistId(a.getId(), therapistA)).isPresent();
        assertThat(patientRepository.findByIdAndTherapistId(a.getId(), therapistB)).isEmpty();
    }
}
