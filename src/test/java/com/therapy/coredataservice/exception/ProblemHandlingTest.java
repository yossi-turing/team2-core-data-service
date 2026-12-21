package com.therapy.coredataservice.exception;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.dto.internal.ProblemDto;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #31 (Contract 5 · LIVE-1): the Problem error schema and its handler.
 */
class ProblemHandlingTest {

    private final ObjectMapper om = new ObjectMapper();
    private final ProblemExceptionHandler handler = new ProblemExceptionHandler();

    @Test
    void expectedSequenceIsOmittedUnlessGap() throws Exception {
        String notActive = om.writeValueAsString(ProblemDto.of("NOT_ACTIVE"));
        assertThat(notActive).isEqualTo("{\"code\":\"NOT_ACTIVE\"}");
        assertThat(notActive).doesNotContain("expectedSequence");

        String gap = om.writeValueAsString(ProblemDto.gap(7));
        assertThat(gap).contains("\"code\":\"GAP\"").contains("\"expectedSequence\":7");
    }

    @Test
    void handlerMapsCodesToContractStatuses() {
        ResponseEntity<ProblemDto> closed = handler.handleProblem(new ProblemException(ProblemCode.CLOSED));
        assertThat(closed.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(closed.getBody().code()).isEqualTo("CLOSED");
        assertThat(closed.getBody().expectedSequence()).isNull();

        ResponseEntity<ProblemDto> notActive = handler.handleProblem(new ProblemException(ProblemCode.NOT_ACTIVE));
        assertThat(notActive.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<ProblemDto> unavailable = handler.handleProblem(new ProblemException(ProblemCode.UNAVAILABLE));
        assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        ResponseEntity<ProblemDto> busy = handler.handleProblem(new ProblemException(ProblemCode.BUSY));
        assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void gapExceptionCarriesExpectedSequence() {
        ResponseEntity<ProblemDto> gap = handler.handleProblem(ProblemException.gap(5));
        assertThat(gap.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(gap.getBody().code()).isEqualTo("GAP");
        assertThat(gap.getBody().expectedSequence()).isEqualTo(5);
    }

    @Test
    void everyCodeHasAStatus() {
        for (ProblemCode code : ProblemCode.values()) {
            assertThat(code.status()).as("status for %s", code).isNotNull();
        }
    }
}
