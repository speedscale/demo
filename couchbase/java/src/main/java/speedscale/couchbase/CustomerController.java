package speedscale.couchbase;

import static com.couchbase.client.java.kv.IncrementOptions.incrementOptions;
import static com.couchbase.client.java.kv.ReplaceOptions.replaceOptions;

import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.kv.GetResult;
import com.couchbase.client.java.kv.LookupInResult;
import com.couchbase.client.java.kv.LookupInSpec;
import com.couchbase.client.java.kv.MutationResult;
import com.couchbase.client.java.kv.ReplaceOptions;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers")
class CustomerController {
    private static final Set<String> TIERS = Set.of("gold", "silver", "bronze");

    private final Couchbase couchbase;

    CustomerController(Couchbase couchbase) {
        this.couchbase = couchbase;
    }

    /** POST and PUT request body. Only POST reads id; PUT takes it from the path. */
    record Input(Long id, String name, String email, String tier, String phone) {
        void validate() {
            if (name == null || name.isEmpty() || email == null || email.isEmpty()) {
                throw ErrorHandler.badRequest("name and email are required");
            }
            if (!TIERS.contains(tierOrDefault())) {
                throw ErrorHandler.badRequest("tier must be one of gold, silver or bronze");
            }
        }

        Customer toCustomer(long id) {
            String storedPhone = phone == null || phone.isEmpty() ? null : phone;
            return new Customer(id, name, email, tierOrDefault(), storedPhone);
        }

        private String tierOrDefault() {
            return tier == null ? "bronze" : tier;
        }
    }

    record Contact(String email, boolean hasPhone) {
    }

    @GetMapping("/{id}")
    ResponseEntity<Customer> get(@PathVariable long id) {
        GetResult result = couchbase.customers().get(Customer.key(id));
        return ResponseEntity.ok().eTag(etag(result.cas())).body(result.contentAs(Customer.class));
    }

    @PostMapping
    ResponseEntity<Customer> create(@RequestBody Input input) {
        input.validate();

        long id = input.id() != null ? input.id() : couchbase.customers()
            .binary()
            .increment(Couchbase.SEQ_KEY, incrementOptions().delta(1).initial(1))
            .content();
        Customer customer = input.toCustomer(id);
        MutationResult result = couchbase.customers().insert(Customer.key(id), customer);

        return ResponseEntity.created(URI.create("/customers/" + id)).eTag(etag(result.cas())).body(customer);
    }

    @PutMapping("/{id}")
    ResponseEntity<Customer> replace(
        @PathVariable long id,
        @RequestBody Input input,
        @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch
    ) {
        input.validate();

        ReplaceOptions options = replaceOptions();
        if (ifMatch != null) {
            options.cas(parseETag(ifMatch));
        }
        Customer customer = input.toCustomer(id);
        MutationResult result = couchbase.customers().replace(Customer.key(id), customer, options);

        return ResponseEntity.ok().eTag(etag(result.cas())).body(customer);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable long id) {
        couchbase.customers().remove(Customer.key(id));
        removeIfPresent(couchbase.carts(), Cart.key(id));
        removeIfPresent(couchbase.sessions(), Session.key(id));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/contact")
    Contact contact(@PathVariable long id) {
        LookupInResult result = couchbase.customers()
            .lookupIn(Customer.key(id), List.of(LookupInSpec.get("email"), LookupInSpec.exists("phone")));
        return new Contact(result.contentAs(0, String.class), result.exists(1));
    }

    private static void removeIfPresent(Collection collection, String key) {
        try {
            collection.remove(key);
        } catch (DocumentNotFoundException ignored) {
        }
    }

    /** CAS is an unsigned 64-bit value, so it is formatted and parsed as unsigned. */
    private static String etag(long cas) {
        return "\"" + Long.toUnsignedString(cas) + "\"";
    }

    private static long parseETag(String value) {
        String cas = value.strip();
        if (cas.length() >= 2 && cas.startsWith("\"") && cas.endsWith("\"")) {
            cas = cas.substring(1, cas.length() - 1);
        }

        try {
            return Long.parseUnsignedLong(cas);
        } catch (NumberFormatException e) {
            throw ErrorHandler.badRequest("If-Match must be a CAS value");
        }
    }
}
