package com.sync.core.diagnosis;

public enum DiagnosisCategory {
    APP_CRASH(Bucket.ENV),
    POPUP_INTERCEPT(Bucket.ENV),
    NETWORK_ERROR(Bucket.ENV),
    WRONG_PAGE(Bucket.ENV),
    TARGET_MISSING(Bucket.REAL),
    ASSERTION_MISMATCH(Bucket.REAL),
    UNKNOWN(Bucket.UNKNOWN);

    private final Bucket bucket;

    DiagnosisCategory(Bucket bucket) {
        this.bucket = bucket;
    }

    public Bucket bucket() {
        return bucket;
    }
}
