package speedscale.couchbase;

import static com.couchbase.client.java.diagnostics.WaitUntilReadyOptions.waitUntilReadyOptions;
import static com.couchbase.client.java.kv.IncrementOptions.incrementOptions;
import static com.couchbase.client.java.kv.UpsertOptions.upsertOptions;

import com.couchbase.client.core.service.ServiceType;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.ClusterOptions;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.Scope;
import com.couchbase.client.java.codec.JacksonJsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Owns the Couchbase connection. Spring creates it before the HTTP port opens, so requests are only accepted
 * once the bucket's KV service is ready and the seed data is written.
 */
@Component
class Couchbase {
    static final String SEQ_KEY = "customer::seq";

    private static final Duration READY_TIMEOUT = Duration.ofSeconds(30);

    private final Cluster cluster;
    private final Collection customers;
    private final Collection carts;
    private final Collection sessions;

    Couchbase(
        @Value("${COUCHBASE_CONNSTR:couchbase://localhost}") String connstr,
        @Value("${COUCHBASE_USERNAME:Administrator}") String username,
        @Value("${COUCHBASE_PASSWORD:password}") String password,
        @Value("${COUCHBASE_BUCKET:demo}") String bucketName,
        ObjectMapper mapper
    ) {
        // Documents go through the same JSON mapper as HTTP bodies: snake_case names, null fields left out.
        // App telemetry is off because the SDK reports it over a WebSocket to the management port (8091), and
        // this app must only talk KV on 11210.
        ClusterOptions options = ClusterOptions.clusterOptions(username, password).environment(env -> env
            .jsonSerializer(JacksonJsonSerializer.create(mapper))
            .disableAppTelemetry(true)
        );
        cluster = Cluster.connect(connstr, options);

        // Bucket.waitUntilReady always checks node health with an HTTP GET to 8091, whatever service types
        // it is given. The cluster-level wait skips that check but does not wait for the bucket, so the seed
        // writes carry the same timeout and the SDK retries them until the bucket is open.
        cluster.waitUntilReady(READY_TIMEOUT, waitUntilReadyOptions().serviceTypes(Set.of(ServiceType.KV)));

        Scope shop = cluster.bucket(bucketName).scope("shop");
        customers = shop.collection("customers");
        carts = shop.collection("carts");
        sessions = shop.collection("sessions");

        seed();
    }

    Collection customers() {
        return customers;
    }

    Collection carts() {
        return carts;
    }

    Collection sessions() {
        return sessions;
    }

    /** Throws a 404 unless the customer document exists. */
    void requireCustomer(long id) {
        if (!customers.exists(Customer.key(id)).exists()) {
            throw ErrorHandler.notFound(ErrorHandler.CUSTOMER_NOT_FOUND);
        }
    }

    @PreDestroy
    void close() {
        cluster.disconnect();
    }

    private void seed() {
        List<Customer> seed = List.of(
            new Customer(1, "Ada Lovelace", "ada@example.com", "gold", "+1-555-0101"),
            new Customer(2, "Grace Hopper", "grace@example.com", "silver", null),
            new Customer(3, "Alan Turing", "alan@example.com", "bronze", null)
        );
        for (Customer customer : seed) {
            customers.upsert(Customer.key(customer.id()), customer, upsertOptions().timeout(READY_TIMEOUT));
        }

        // A delta of 0 creates the counter at 3 when it is missing and leaves an existing one alone.
        customers.binary().increment(SEQ_KEY, incrementOptions().delta(0).initial(3).timeout(READY_TIMEOUT));
    }
}
