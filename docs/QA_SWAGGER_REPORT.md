# דוח QA – Swagger UI מול `docs/openapi.yaml`

**ענף:** `feat/e2e-integration-tests-and-qa`  
**היקף:** השוואה של כל נקודות הקצה שמופיעות ב-Controllers (וכך גם ב-`/swagger-ui.html`, שנוצר אוטומטית ע"י springdoc) מול החוזה הרשמי `docs/openapi.yaml` ומול אוסף ה-Postman.

## טבלת השוואה

| נתיב | Controller | openapi.yaml (לפני) | openapi.yaml (אחרי) | Postman |
| :--- | :---: | :---: | :---: | :---: |
| `POST /api/v1/auth/register` | ✅ | ❌ חסר | ✅ | ✅ 0.1, 0.2 |
| `POST /api/v1/auth/login` | ✅ | ✅ | ✅ | ✅ 0.3 |
| `GET /api/v1/therapists/me` | ✅ | ✅ | ✅ | ✅ 0.4 |
| `PUT /api/v1/therapists/me` | ✅ | ❌ חסר | ✅ | ✅ 0.5 |
| `GET /api/v1/patients` | ✅ | ⚠️ סכמה שגויה (PatientDto במקום PatientSummaryDto) | ✅ | ✅ 1.2 |
| `POST /api/v1/patients` | ✅ | ⚠️ בלי סכמת תגובה | ✅ | ✅ 1.1 |
| `GET /api/v1/patients/{patientId}` | ✅ | ⚠️ בלי סכמת תגובה | ✅ | ✅ 1.3 |
| `PUT /api/v1/patients/{patientId}` | ✅ | ⚠️ בלי סכמת תגובה | ✅ | ✅ 1.4 |
| `GET /api/v1/characters` | ✅ | ✅ (כולל `avatarUrl`) | ✅ | ✅ 1.5 |
| `GET /api/v1/characters/{characterId}` | ✅ | ❌ חסר | ✅ | ✅ 1.6 |
| `POST /api/v1/sessions` | ✅ | ✅ | ✅ | ✅ 2.1 |
| `GET /api/v1/patients/{patientId}/sessions` | ✅ | ⚠️ בלי סכמת תגובה | ✅ | ✅ 4.2 |
| `GET /api/v1/sessions/{sessionId}` | ✅ | ✅ | ✅ | ✅ 4.1 |
| `PATCH /api/v1/sessions/{sessionId}/notes` | ✅ | ⚠️ בלי סכמת תגובה | ✅ | ✅ 4.3 |
| `POST /api/v1/sessions/{sessionId}/steering` | ❌ לא ממומש | ✅ | ✅ מסומן PLANNED | ✅ 6.1 |
| `POST /api/v1/sessions/{sessionId}/end` | ❌ לא ממומש | ✅ | ✅ מסומן PLANNED | ✅ 6.2 |
| `GET /internal/api/v1/sessions/{sessionId}/context` | ✅ | ⚠️ אנימציות עם `displayName` שלא קיים בתגובה | ✅ `AnimationContextDto` | ✅ 3.1, 4.4 |
| `POST /internal/api/v1/sessions/{sessionId}/complete` | ✅ | ⚠️ בלי סכמת תגובה | ✅ + Idempotency/409 | ✅ 3.2–3.4 |

## ממצאים ותיקונים

1. **נתיבים חסרים בחוזה:** `register`, `PUT /therapists/me` ו-`GET /characters/{characterId}` היו קיימים בקוד אבל לא ב-`openapi.yaml`. נוספו.
2. **סכמות שגויות או חסרות:** נוספו `RegisterRequest`, `TherapistUpdateRequest`, `PatientSummaryDto`, `AnimationContextDto`, `SessionCompleteResponseDto` ו-`ApiErrorResponse`. כמו כן נוספו לכל נתיב תגובות השגיאה 400/401/403/404/409 בפורמט האחיד.
3. **Idempotency של `/complete` (באג):** לפי האפיון (סעיף 5.2), Retry עם אותו תוכן צריך להחזיר `200`, ותוכן שונה צריך להחזיר `409`. בפועל השרת החזיר `400` בשני המקרים. **תוקן**: נוספו `transcriptArchived` ו-`transcriptPayloadHash` (SHA-256) ל-`TherapySession`, ו-`ConflictException` שממופה ל-409.
4. **`steering` ו-`end` לא ממומשים:** שני הנתיבים מוגדרים בחוזה, אבל אין להם Controller, ולכן השרת מחזיר עליהם 404. בחוזה הם מסומנים עכשיו `x-implementation-status: planned`, וב-Postman הם נמצאים בתיקייה נפרדת (6) שמקבלת 200 או 404. **נדרש Issue נפרד למימוש**, כולל לקוח HTTP מול צוות 3.

## צ'קליסט לבדיקה ידנית ב-Swagger UI

הבדיקה הידנית דורשת שרת רץ (`docker compose up` או `mvn spring-boot:run`) ודפדפן שפתוח על `http://localhost:8080/swagger-ui.html`.

- [ ] כל הנתיבים בטבלה (חוץ מ-steering ו-end) מופיעים תחת התגיות `Contract 1` ו-`Contract 5`.
- [ ] ב-Authorize: `bearerAuth` עובד עם JWT שהתקבל מ-`/auth/register`, ו-`internalServiceKey` עובד עם `team2-internal-secret-key-dev`.
- [ ] `register` ו-`login` לא מציגים מנעול (`@SecurityRequirements` ריק).
- [ ] נתיבי `/internal/**` מציגים את `internalServiceKey` ולא את `bearerAuth`.
- [ ] שמות השדות בדוגמאות התגובה זהים לסכמות ב-`openapi.yaml`.

## Actual QA Execution Results - 2026-11-30

### Maven Tests
- Total tests: 106
- Failures: 0
- Errors: 0
- Skipped: 0
- End-to-end integration tests: 11 passed
- Result: BUILD SUCCESS

### Postman / Newman
- Requests executed: 28
- Assertions passed: 57/57
- Failed assertions: 0
- Total execution time: 3.1 seconds
- Average response time: 28 ms

### Verified Functionality
- Therapist registration and JWT authentication.
- Patient CRUD and therapist profile management.
- Character catalog including avatarUrl.
- Session creation and completion.
- PII stripping from AI session context.
- Identical completion retry: HTTP 200.
- Different completion payload: HTTP 409.
- No transcript duplication on sequential retries.
- Unauthorized access rejected with HTTP 401.
- Tenant isolation and encryption-at-rest integration tests passed.

### Swagger Findings
- Swagger UI was successfully opened.
- All 16 implemented API operations were found.
- Generated Swagger documents only HTTP 200 responses.
- Registration, patient creation and session creation actually return HTTP 201.
- Error responses documented in openapi.yaml are missing from generated Swagger.
- Full schema and security metadata parity remains unverified.

### Known Limitations
- Steering and end endpoints are not implemented and return HTTP 404.
- Newman accepts these responses as planned functionality.
- Tests were executed against H2, not PostgreSQL.
- PostgreSQL schema migration compatibility was not verified.
- Concurrent completion requests were not tested.
- No explicit repository locking or entity versioning was found.
- Concurrent idempotency remains a potential race condition.

### Conclusion
All executed automated assertions passed.
The implemented sequential workflows were verified.
The documented limitations require follow-up.

