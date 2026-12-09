package speedscale.couchbase;

import java.util.List;

/** A document in the carts collection. */
record Cart(long customerId, List<Item> items, long itemCount) {
    record Item(String sku, int qty) {
    }

    static String key(long customerId) {
        return "cart::" + customerId;
    }
}
