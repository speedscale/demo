package speedscale.couchbase;

import static com.couchbase.client.java.kv.MutateInOptions.mutateInOptions;

import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.java.kv.MutateInResult;
import com.couchbase.client.java.kv.MutateInSpec;
import com.couchbase.client.java.kv.StoreSemantics;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers/{id}/cart")
class CartController {
    private final Couchbase couchbase;

    CartController(Couchbase couchbase) {
        this.couchbase = couchbase;
    }

    record Total(long customerId, long itemCount) {
    }

    /** One sub-document mutation that creates the cart on first use and bumps the item count. */
    @PostMapping("/items")
    Total addItem(@PathVariable long id, @RequestBody Cart.Item item) {
        if (item.sku() == null || item.sku().isEmpty() || item.qty() < 1) {
            throw ErrorHandler.badRequest("sku is required and qty must be at least 1");
        }
        couchbase.requireCustomer(id);

        List<MutateInSpec> specs = List.of(
            MutateInSpec.upsert("customer_id", id),
            MutateInSpec.arrayAppend("items", List.of(item)).createPath(),
            MutateInSpec.increment("item_count", item.qty()).createPath()
        );
        MutateInResult result = couchbase.carts()
            .mutateIn(Cart.key(id), specs, mutateInOptions().storeSemantics(StoreSemantics.UPSERT));

        return new Total(id, result.contentAs(2, Long.class));
    }

    @GetMapping
    Cart get(@PathVariable long id) {
        try {
            return couchbase.carts().get(Cart.key(id)).contentAs(Cart.class);
        } catch (DocumentNotFoundException e) {
            return new Cart(id, List.of(), 0);
        }
    }
}
