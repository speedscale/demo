package speedscale.pos;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

public final class PosDemo extends JPanel {
    static final String TRANSACTION_HEADER = "X-Demo-Transaction";

    private final URI catalog;
    private final URI inventory;
    private final JTextField skuField = new JTextField(12);
    private final JButton addButton = new JButton("Add item");
    private final JButton clearButton = new JButton("Clear cart");
    private final JLabel status = new JLabel("Ready");
    private final JLabel subtotal = new JLabel("Subtotal $0.00");
    private final DefaultTableModel rows = new DefaultTableModel(
            new String[]{"Item", "SKU", "Quantity", "Unit price", "Line total"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final Map<String, CartLine> cart = new LinkedHashMap<>();
    private final NumberFormat currency = NumberFormat.getCurrencyInstance(Locale.US);
    private String transactionId = UUID.randomUUID().toString();

    PosDemo(URI catalog, URI inventory) {
        super(new BorderLayout(0, 12));
        this.catalog = catalog;
        this.inventory = inventory;
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        skuField.setName("skuField");
        addButton.setName("addItemButton");
        clearButton.setName("clearCartButton");
        status.setName("statusLabel");
        subtotal.setName("subtotalLabel");

        JLabel skuLabel = new JLabel("SKU");
        skuLabel.setLabelFor(skuField);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
        controls.add(skuLabel);
        controls.add(skuField);
        controls.add(addButton);
        controls.add(clearButton);

        JPanel header = new JPanel(new BorderLayout(0, 8));
        header.add(controls, BorderLayout.NORTH);
        header.add(new JLabel("Try MUG-01, TOTE-01, or LAMP-01 (out of stock)."),
                BorderLayout.SOUTH);

        JTable table = new JTable(rows);
        table.setName("cartTable");
        table.setFillsViewportHeight(true);
        table.setRowHeight(24);

        subtotal.setFont(subtotal.getFont().deriveFont(Font.BOLD));
        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.add(status, BorderLayout.CENTER);
        footer.add(subtotal, BorderLayout.LINE_END);

        add(header, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        skuField.addActionListener(event -> addItem());
        addButton.addActionListener(event -> addItem());
        clearButton.addActionListener(event -> {
            cart.clear();
            transactionId = UUID.randomUUID().toString();
            refreshCart();
            status.setText("Cart cleared");
            skuField.requestFocusInWindow();
        });
    }

    private void addItem() {
        String sku = skuField.getText().trim().toUpperCase(Locale.ROOT);
        if (!sku.matches("[A-Z0-9-]{1,32}")) {
            status.setText("Enter a valid SKU.");
            return;
        }

        CartLine existing = cart.get(sku);
        int quantity = existing == null ? 1 : existing.quantity + 1;
        String currentTransaction = transactionId;
        setSearching(true);
        status.setText("Looking up " + sku + "...");

        new SwingWorker<CartLine, Void>() {
            @Override
            protected CartLine doInBackground() throws IOException {
                Properties item = lookupApi(catalog.resolve("/items/" + sku), currentTransaction);
                Properties stock = lookupApi(inventory.resolve("/stock/" + sku), currentTransaction);
                return new CartLine(item.getProperty("name"), Integer.parseInt(item.getProperty("unitPriceCents")),
                        quantity, Integer.parseInt(stock.getProperty("available")));
            }

            @Override
            protected void done() {
                try {
                    CartLine line = get();
                    if (line.quantity > line.available) {
                        status.setText("Insufficient stock for " + sku + ".");
                        return;
                    }
                    cart.put(sku, line);
                    refreshCart();
                    status.setText("Added " + line.name + ".");
                    skuField.selectAll();
                } catch (ExecutionException exception) {
                    if (exception.getCause() instanceof FileNotFoundException) {
                        status.setText("Unknown SKU " + sku + ".");
                    } else {
                        status.setText("Could not reach or read a backend. Try again.");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    status.setText("Lookup interrupted. Try again.");
                } finally {
                    setSearching(false);
                    skuField.requestFocusInWindow();
                }
            }
        }.execute();
    }

    private static Properties lookupApi(URI url, String transactionId) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(2500);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty(TRANSACTION_HEADER, transactionId);
        try {
            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new FileNotFoundException(url.toString());
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " from " + url);
            }
            try (InputStreamReader body =
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                Properties properties = new Properties();
                properties.load(body);
                return properties;
            }
        } finally {
            connection.disconnect();
        }
    }

    private void setSearching(boolean searching) {
        skuField.setEnabled(!searching);
        addButton.setEnabled(!searching);
        clearButton.setEnabled(!searching);
    }

    private void refreshCart() {
        rows.setRowCount(0);
        long total = 0;
        for (Map.Entry<String, CartLine> entry : cart.entrySet()) {
            CartLine line = entry.getValue();
            long lineTotal = (long) line.unitPriceCents * line.quantity;
            rows.addRow(new Object[]{line.name, entry.getKey(), line.quantity,
                    formatCents(line.unitPriceCents), formatCents(lineTotal)});
            total += lineTotal;
        }
        subtotal.setText("Subtotal " + formatCents(total));
    }

    private String formatCents(long cents) {
        return currency.format(BigDecimal.valueOf(cents, 2));
    }

    public static void main(String[] args) {
        if (args.length != 0 && args.length != 2) {
            System.err.println("Usage: PosDemo [catalog-base-url inventory-base-url]");
            System.exit(2);
        }

        URI catalog = URI.create(args.length == 2 ? args[0] : "http://127.0.0.1:8091");
        URI inventory = URI.create(args.length == 2 ? args[1] : "http://127.0.0.1:8092");
        SwingUtilities.invokeLater(() -> {
            JFrame window = new JFrame("Point of sale");
            window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            window.setContentPane(new PosDemo(catalog, inventory));
            window.pack();
            window.setLocationRelativeTo(null);
            window.setVisible(true);
        });
    }

    private static final class CartLine {
        private final String name;
        private final int unitPriceCents;
        private final int quantity;
        private final int available;

        private CartLine(String name, int unitPriceCents, int quantity, int available) {
            this.name = name;
            this.unitPriceCents = unitPriceCents;
            this.quantity = quantity;
            this.available = available;
        }
    }
}
