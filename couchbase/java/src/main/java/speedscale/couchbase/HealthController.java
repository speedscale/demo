package speedscale.couchbase;

import com.couchbase.client.core.error.CouchbaseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {
    private static final Logger log = LoggerFactory.getLogger(HealthController.class);

    private final Couchbase couchbase;

    HealthController(Couchbase couchbase) {
        this.couchbase = couchbase;
    }

    record Status(String status) {
    }

    /** Healthy when a KV round trip succeeds; whether the counter exists does not matter. */
    @GetMapping("/health")
    ResponseEntity<?> health() {
        try {
            couchbase.customers().exists(Couchbase.SEQ_KEY);
            return ResponseEntity.ok(new Status("ok"));
        } catch (CouchbaseException e) {
            log.warn("health check failed", e);
            ErrorHandler.Body body = new ErrorHandler.Body(e.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }
    }
}
