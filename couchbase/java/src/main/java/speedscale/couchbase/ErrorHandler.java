package speedscale.couchbase;

import com.couchbase.client.core.error.CasMismatchException;
import com.couchbase.client.core.error.DocumentExistsException;
import com.couchbase.client.core.error.DocumentNotFoundException;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Turns every exception a request handler throws into a {"error": "..."} response. Spring routes exceptions
 * here from all controllers. The Couchbase mappings use the customer messages because only the customer
 * endpoints let those exceptions through; the session and cart endpoints catch their own.
 */
@RestControllerAdvice
class ErrorHandler {
    static final String CUSTOMER_NOT_FOUND = "customer not found";

    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    record Body(String error) {
    }

    static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    @ExceptionHandler(DocumentNotFoundException.class)
    ResponseEntity<Body> documentNotFound() {
        return error(HttpStatus.NOT_FOUND, CUSTOMER_NOT_FOUND);
    }

    @ExceptionHandler(DocumentExistsException.class)
    ResponseEntity<Body> documentExists() {
        return error(HttpStatus.CONFLICT, "customer already exists");
    }

    @ExceptionHandler(CasMismatchException.class)
    ResponseEntity<Body> casMismatch() {
        return error(HttpStatus.PRECONDITION_FAILED, "customer was modified");
    }

    /** A path variable that failed conversion; {id} is the only one, so this is always a non-integer id. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Body> badId() {
        return error(HttpStatus.BAD_REQUEST, "customer id must be an integer");
    }

    /** Missing, malformed, or mistyped JSON body. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Body> badBody() {
        return error(HttpStatus.BAD_REQUEST, "malformed JSON body");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Body> status(ResponseStatusException e) {
        return error(e.getStatusCode(), e.getReason());
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<Body> noRoute() {
        return error(HttpStatus.NOT_FOUND, "not found");
    }

    /** Keeps Spring's Allow header listing the methods the path does support. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Body> wrongMethod(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .headers(e.getHeaders())
            .body(new Body("method not allowed"));
    }

    /** Spring's other errors (unsupported content type, say) keep their status; anything else is a 500. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Body> unexpected(Exception e) {
        if (e instanceof ErrorResponse response) {
            return error(response.getStatusCode(), response.getBody().getDetail());
        }

        log.error("request failed", e);
        String message = Objects.requireNonNullElse(e.getMessage(), e.toString());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, message);
    }

    private static ResponseEntity<Body> error(HttpStatusCode status, String message) {
        return ResponseEntity.status(status).body(new Body(message));
    }
}
