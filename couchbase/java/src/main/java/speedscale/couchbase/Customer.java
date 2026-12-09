package speedscale.couchbase;

/** A document in the customers collection. A null phone is left out of the JSON. */
record Customer(long id, String name, String email, String tier, String phone) {
    static String key(long id) {
        return "customer::" + id;
    }
}
