package speedscale.couchbase;

import java.time.Duration;

/** A document in the sessions collection. */
record Session(long customerId, String token) {
    static final Duration EXPIRY = Duration.ofSeconds(1800);

    static String key(long customerId) {
        return "session::" + customerId;
    }
}
