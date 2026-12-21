package com.therapy.coredataservice.exception;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): thrown by internal LIVE-1 handlers to produce a
 * {@code ProblemDto} response. Carries a {@link ProblemCode} and, only for {@code GAP},
 * the expected sequence number.
 */
public class ProblemException extends RuntimeException {

    private final ProblemCode code;
    private final Integer expectedSequence;

    public ProblemException(ProblemCode code) {
        super(code.name());
        this.code = code;
        this.expectedSequence = null;
    }

    private ProblemException(Integer expectedSequence) {
        super(ProblemCode.GAP.name());
        this.code = ProblemCode.GAP;
        this.expectedSequence = expectedSequence;
    }

    /** GAP with the sequence number the caller was expected to send next. */
    public static ProblemException gap(int expectedSequence) {
        return new ProblemException(Integer.valueOf(expectedSequence));
    }

    public ProblemCode getCode() {
        return code;
    }

    public Integer getExpectedSequence() {
        return expectedSequence;
    }
}
