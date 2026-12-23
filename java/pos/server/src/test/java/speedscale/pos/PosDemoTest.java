package speedscale.pos;

import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

public final class PosDemoTest {
    public static void main(String[] args) throws Exception {
        List<String> catalogTransactions = Collections.synchronizedList(new ArrayList<>());
        List<String> inventoryTransactions = Collections.synchronizedList(new ArrayList<>());
        HttpServer catalog = DemoBackends.startCatalog(0, recordTransactions(catalogTransactions));
        try {
            HttpServer inventory = DemoBackends.startInventory(0, recordTransactions(inventoryTransactions));
            try {
                runCartTest(catalog, inventory, catalogTransactions, inventoryTransactions);
            } finally {
                inventory.stop(0);
            }
        } finally {
            catalog.stop(0);
        }
        System.out.println("PASS: Swing cart, both HTTP APIs, and lookup failures");
    }

    private static Filter recordTransactions(List<String> requests) {
        return new Filter() {
            @Override
            public void doFilter(HttpExchange exchange, Chain chain) throws IOException {
                requests.add(exchange.getRequestHeaders().getFirst(PosDemo.TRANSACTION_HEADER));
                chain.doFilter(exchange);
            }

            @Override
            public String description() {
                return "Record transaction headers";
            }
        };
    }

    private static void runCartTest(HttpServer catalog, HttpServer inventory,
            List<String> catalogTransactions, List<String> inventoryTransactions) throws Exception {
        PosDemo app = onEdt(() -> new PosDemo(baseUrl(catalog), baseUrl(inventory)));
        JTextField skuField = find(app, "skuField", JTextField.class);
        JButton addButton = find(app, "addItemButton", JButton.class);
        JButton clearButton = find(app, "clearCartButton", JButton.class);
        JTable cart = find(app, "cartTable", JTable.class);
        JLabel subtotal = find(app, "subtotalLabel", JLabel.class);
        JLabel status = find(app, "statusLabel", JLabel.class);
        JLabel due = find(app, "totalLabel", JLabel.class);
        JButton checkout = find(app, "checkoutButton", JButton.class);
        JButton quickAdd = find(app, "quickAdd-TAPE-01", JButton.class);
        expect(false, onEdt(checkout::isEnabled));

        addSku(skuField, addButton, "mug-01");
        expect("Added Ceramic mug.", onEdt(status::getText));
        expect("$12.50", onEdt(subtotal::getText));
        expect(1, onEdt(cart::getRowCount));

        addSku(skuField, addButton, "MUG-01");
        expect(2, onEdt(() -> cart.getValueAt(0, 2)));
        expect("$25.00", onEdt(() -> cart.getValueAt(0, 4)));

        addSku(skuField, addButton, "TOTE-01");
        expect("Added Canvas tote.", onEdt(status::getText));
        expect("$32.50", onEdt(subtotal::getText));
        expect(2, onEdt(cart::getRowCount));

        addSku(skuField, addButton, "LAMP-01");
        expect("Insufficient stock for LAMP-01.", onEdt(status::getText));
        expect("$32.50", onEdt(subtotal::getText));

        addSku(skuField, addButton, "UNKNOWN");
        expect("Unknown SKU UNKNOWN.", onEdt(status::getText));
        expect(2, onEdt(cart::getRowCount));

        expect(5, catalogTransactions.size());
        expect(4, inventoryTransactions.size());
        String transaction = catalogTransactions.get(0);
        if (transaction == null || transaction.isBlank()) {
            throw new AssertionError("Expected a transaction header");
        }
        expect(Collections.nCopies(5, transaction), catalogTransactions);
        expect(Collections.nCopies(4, transaction), inventoryTransactions);

        onEdt(() -> {
            clearButton.doClick(0);
            return null;
        });
        expect("Cart cleared", onEdt(status::getText));
        expect("$0.00", onEdt(subtotal::getText));
        expect(0, onEdt(cart::getRowCount));

        addSku(skuField, addButton, "MUG-01");
        String newTransaction = catalogTransactions.get(5);
        if (newTransaction == null || transaction.equals(newTransaction)) {
            throw new AssertionError("Expected a new transaction after clearing the cart");
        }
        expect(newTransaction, inventoryTransactions.get(4));

        onEdt(() -> {
            quickAdd.doClick(0);
            return null;
        });
        waitForLookup(addButton, "TAPE-01");
        expect("Added 25 ft. tape measure.", onEdt(status::getText));
        expect("$25.47", onEdt(subtotal::getText));
        expect("$27.57", onEdt(due::getText));
        expect(newTransaction, catalogTransactions.get(6));
        expect(newTransaction, inventoryTransactions.get(5));

        onEdt(() -> {
            checkout.doClick(0);
            return null;
        });
        expect("Demo checkout complete. Total $27.57.", onEdt(status::getText));
        expect("Start next order", onEdt(checkout::getText));
        expect(2, onEdt(cart::getRowCount));
        expect(false, onEdt(addButton::isEnabled));
        expect(false, onEdt(quickAdd::isEnabled));

        onEdt(() -> {
            checkout.doClick(0);
            return null;
        });
        expect("Ready to scan", onEdt(status::getText));
        expect(false, onEdt(checkout::isEnabled));
        expect("$0.00", onEdt(due::getText));
        expect(0, onEdt(cart::getRowCount));

        addSku(skuField, addButton, "MUG-01");
        if (newTransaction.equals(catalogTransactions.get(7))) {
            throw new AssertionError("Expected a new transaction after checkout");
        }

        inventory.stop(0);
        addSku(skuField, addButton, "TOTE-01");
        expect("Could not reach or read a backend. Try again.", onEdt(status::getText));
        expect("$12.50", onEdt(subtotal::getText));
        expect(1, onEdt(cart::getRowCount));
    }

    private static URI baseUrl(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static void addSku(JTextField skuField, JButton addButton, String sku) throws Exception {
        onEdt(() -> {
            skuField.setText(sku);
            addButton.doClick(0);
            return null;
        });
        waitForLookup(addButton, sku);
    }

    private static void waitForLookup(JButton addButton, String sku) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (!onEdt(addButton::isEnabled)) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Lookup timed out for " + sku);
            }
            Thread.sleep(20);
        }
    }

    private static <T extends Component> T find(PosDemo app, String name, Class<T> type)
            throws Exception {
        return onEdt(() -> {
            Component component = find(app, name);
            if (component == null) {
                throw new AssertionError("Missing Swing component " + name);
            }
            return type.cast(component);
        });
    }

    private static Component find(Component component, String name) {
        if (name.equals(component.getName())) {
            return component;
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                Component match = find(child, name);
                if (match != null) {
                    return match;
                }
            }
        }
        return null;
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    private static void expect(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
