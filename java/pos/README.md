# Java self-checkout demo

The Swing app simulates a hardware-store self-checkout lane. Each successful lookup calls the Catalog API for the name and price and the Inventory API for available stock. The backends serve synthetic data on separate local ports.

See [Windows capture and GKE replay](WINDOWS-GKE.md) to record a checkout with the Java Agent, create a Speedscale Cloud snapshot and run Robot Framework against recorded replies. The [VS Code workspace](Checkout.code-workspace) includes tasks for each step.

## Run

Install a JDK version 11 or later. From the `java/pos` directory, compile and start the backends in one terminal.

```text
javac --release 11 -d build server/src/main/java/speedscale/pos/PosDemo.java server/src/main/java/speedscale/pos/DemoBackends.java
java -cp build speedscale.pos.DemoBackends
```

In another terminal, start the app.

```text
java -cp build speedscale.pos.PosDemo
```

On systems with Make, you can use `make backends` and `make run` from separate terminals instead.

Select **Tape measure**, **Driver bits**, and **Work gloves** to add the three hardware items. The subtotal should be **$46.93** and the total with demo tax should be **$50.80**. You can also enter a SKU and select **Add item**. Try `LAMP-01` to see the out-of-stock message. **Complete checkout** shows the order total. **Start next order** or **Clear cart** resets the cart and starts a new transaction.

## APIs

| API | Example request | Response fields |
| --- | --- | --- |
| Catalog | `GET http://127.0.0.1:8091/items/MUG-01` | `name`, `unitPriceCents` |
| Inventory | `GET http://127.0.0.1:8092/stock/MUG-01` | `available` |

Responses use UTF-8 text with one `key=value` pair per line. Both requests carry the same `X-Demo-Transaction` header for the life of a cart. To point the app at a different pair of API servers or mocks, pass the Catalog and Inventory base URLs in that order.

```text
java -cp build speedscale.pos.PosDemo http://127.0.0.1:8091 http://127.0.0.1:8092
```

Swing controls have component names for UI scripts. The SKU field is `skuField`, the add button is `addItemButton`, the clear button is `clearCartButton`, and checkout is `checkoutButton`. Read results from `cartTable`, `subtotalLabel`, `totalLabel`, and `statusLabel`.

Run `make test` to drive the Swing controls headlessly against both local backends.

Run `python3 -m unittest discover -s scripts` to check the private Service and snapshot exporter without a cluster.
