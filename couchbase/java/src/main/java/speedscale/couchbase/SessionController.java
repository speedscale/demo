package speedscale.couchbase;

import static com.couchbase.client.java.kv.UpsertOptions.upsertOptions;

import com.couchbase.client.core.error.DocumentNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers/{id}/session")
class SessionController {
    private final Couchbase couchbase;

    SessionController(Couchbase couchbase) {
        this.couchbase = couchbase;
    }

    @PostMapping
    ResponseEntity<Session> create(@PathVariable long id) {
        couchbase.requireCustomer(id);

        Session session = new Session(id, "sess-" + id);
        couchbase.sessions().upsert(Session.key(id), session, upsertOptions().expiry(Session.EXPIRY));
        return ResponseEntity.status(HttpStatus.CREATED).body(session);
    }

    /** Reading a session also pushes its expiry back out. */
    @GetMapping
    Session get(@PathVariable long id) {
        try {
            return couchbase.sessions().getAndTouch(Session.key(id), Session.EXPIRY).contentAs(Session.class);
        } catch (DocumentNotFoundException e) {
            throw ErrorHandler.notFound("session not found");
        }
    }
}
