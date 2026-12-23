package speedscale.pos;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Font;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

public final class PosDemo extends JPanel {
    static final String TRANSACTION_HEADER = "X-Demo-Transaction";

    private static final Color INK = new Color(0x232723);
    private static final Color MUTED = new Color(0x565D56);
    private static final Color PAPER = new Color(0xF5F3EF);
    private static final Color LINE = new Color(0xDEDCD7);
    private static final Color ORANGE = new Color(0xBD460D);
    private static final Color WHITE = Color.WHITE;
    private static final BigDecimal TAX_RATE = new BigDecimal("0.0825");

    private final URI catalog;
    private final URI inventory;
    private final JTextField skuField = new JTextField(12);
    private final JButton addButton = new JButton("Add item");
    private final JButton clearButton = new JButton("Clear cart");
    private final JLabel status = label("Ready to scan", 14, Font.BOLD, INK);
    private final JLabel itemCount = label("0 items", 14, Font.BOLD, MUTED);
    private final JLabel subtotal = label("$0.00", 16, Font.BOLD, INK);
    private final JLabel tax = label("$0.00", 16, Font.BOLD, INK);
    private final JLabel totalDue = label("$0.00", 46, Font.BOLD, INK);
    private final JButton checkoutButton = new JButton("Complete checkout");
    private final List<JButton> quickButtons = List.of(new JButton(), new JButton(), new JButton());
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
    private boolean checkedOut;

    PosDemo(URI catalog, URI inventory) {
        super(new BorderLayout());
        this.catalog = catalog;
        this.inventory = inventory;
        setBackground(PAPER);
        setPreferredSize(new Dimension(1080, 654));

        skuField.setName("skuField");
        addButton.setName("addItemButton");
        clearButton.setName("clearCartButton");
        status.setName("statusLabel");
        subtotal.setName("subtotalLabel");
        totalDue.setName("totalLabel");
        checkoutButton.setName("checkoutButton");

        JPanel basket = new JPanel(new BorderLayout(0, 16));
        basket.setOpaque(false);
        basket.add(scanPanel(), BorderLayout.NORTH);
        basket.add(cartPanel(), BorderLayout.CENTER);

        JPanel content = new JPanel(new BorderLayout(18, 0));
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(22, 24, 18, 24));
        content.add(basket, BorderLayout.CENTER);
        content.add(summaryPanel(), BorderLayout.LINE_END);

        status.setOpaque(true);
        status.setBackground(new Color(0xEAE8E2));
        status.setBorder(BorderFactory.createEmptyBorder(12, 24, 12, 24));
        add(banner(), BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        skuField.addActionListener(event -> addItem());
        addButton.addActionListener(event -> addItem());
        clearButton.addActionListener(event -> resetCart("Cart cleared"));
        checkoutButton.addActionListener(event -> {
            if (checkedOut) {
                resetCart("Ready to scan");
                return;
            }
            checkedOut = true;
            setSearching(true);
            checkoutButton.setEnabled(true);
            checkoutButton.setText("Start next order");
            status.setText("Demo checkout complete. Total " + totalDue.getText() + ".");
        });
        setSearching(false);
    }

    private JPanel banner() {
        JPanel banner = new JPanel(new BorderLayout());
        banner.setBackground(INK);
        banner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 5, 0, ORANGE),
                BorderFactory.createEmptyBorder(17, 24, 17, 24)));
        banner.add(label("Worksite Supply", 26, Font.BOLD, WHITE), BorderLayout.LINE_START);
        banner.add(label("Self-checkout", 17, Font.BOLD, new Color(0xF6CCB9)), BorderLayout.LINE_END);
        return banner;
    }

    private JPanel scanPanel() {
        JPanel card = card();
        JPanel content = stack();
        JLabel heading = label("Scan your items", 27, Font.BOLD, INK);
        heading.setLabelFor(skuField);
        content.add(heading);
        content.add(Box.createVerticalStrut(4));
        content.add(label("Enter a SKU or choose a quick-add item.", 14, Font.PLAIN, MUTED));
        content.add(Box.createVerticalStrut(13));

        skuField.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 18));
        skuField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(9, 11, 9, 11)));
        styleButton(addButton, true);
        JPanel entry = new JPanel(new BorderLayout(8, 0));
        entry.setOpaque(false);
        entry.setAlignmentX(LEFT_ALIGNMENT);
        entry.add(skuField, BorderLayout.CENTER);
        entry.add(addButton, BorderLayout.LINE_END);
        content.add(entry);
        content.add(Box.createVerticalStrut(10));

        JPanel shortcuts = new JPanel(new GridLayout(1, 3, 8, 0));
        shortcuts.setOpaque(false);
        shortcuts.setAlignmentX(LEFT_ALIGNMENT);
        quickAdd(shortcuts, quickButtons.get(0), "Tape measure", "TAPE-01");
        quickAdd(shortcuts, quickButtons.get(1), "Driver bits", "BITS-01");
        quickAdd(shortcuts, quickButtons.get(2), "Work gloves", "GLOVE-01");
        content.add(shortcuts);
        card.add(content, BorderLayout.CENTER);
        return card;
    }

    private void quickAdd(JPanel shortcuts, JButton button, String text, String sku) {
        button.setName("quickAdd-" + sku);
        button.setText(text);
        button.setToolTipText("Add " + sku);
        styleButton(button, false);
        button.addActionListener(event -> {
            skuField.setText(sku);
            addItem();
        });
        shortcuts.add(button);
    }

    private JPanel cartPanel() {
        JPanel card = card();
        JPanel heading = new JPanel(new BorderLayout());
        heading.setOpaque(false);
        heading.add(label("Basket", 23, Font.BOLD, INK), BorderLayout.LINE_START);
        heading.add(itemCount, BorderLayout.LINE_END);
        card.add(heading, BorderLayout.NORTH);

        JTable table = new JTable(rows);
        table.setName("cartTable");
        table.setFillsViewportHeight(true);
        table.setBackground(WHITE);
        table.setForeground(INK);
        table.setSelectionBackground(new Color(0xFAEADC));
        table.setSelectionForeground(INK);
        table.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        table.setRowHeight(43);
        table.setShowVerticalLines(false);
        table.setGridColor(LINE);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setBackground(PAPER);
        table.getTableHeader().setForeground(MUTED);
        table.getTableHeader().setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
        ((DefaultTableCellRenderer) table.getTableHeader().getDefaultRenderer())
                .setHorizontalAlignment(JLabel.LEADING);

        int[] widths = {204, 100, 74, 97, 101};
        DefaultTableCellRenderer cell = new DefaultTableCellRenderer();
        cell.setBorder(BorderFactory.createEmptyBorder(0, 9, 0, 9));
        for (int index = 0; index < widths.length; index++) {
            table.getColumnModel().getColumn(index).setPreferredWidth(widths[index]);
            table.getColumnModel().getColumn(index).setCellRenderer(cell);
        }
        JScrollPane tablePane = new JScrollPane(table);
        tablePane.setColumnHeaderView(table.getTableHeader());
        tablePane.setBorder(BorderFactory.createLineBorder(LINE));
        card.add(tablePane, BorderLayout.CENTER);
        return card;
    }

    private JPanel summaryPanel() {
        JPanel card = card();
        card.setPreferredSize(new Dimension(334, 0));

        JPanel summary = stack();
        summary.add(label("Order summary", 23, Font.BOLD, INK));
        summary.add(Box.createVerticalStrut(24));
        summary.add(amountRow("Subtotal", subtotal));
        summary.add(Box.createVerticalStrut(11));
        summary.add(amountRow("Demo tax (8.25%)", tax));
        summary.add(Box.createVerticalStrut(20));

        JPanel total = new JPanel(new BorderLayout(0, 4));
        total.setAlignmentX(LEFT_ALIGNMENT);
        total.setBackground(new Color(0xF9EDE5));
        total.setBorder(BorderFactory.createEmptyBorder(14, 15, 14, 15));
        total.add(label("Total due", 16, Font.BOLD, INK), BorderLayout.NORTH);
        total.add(totalDue, BorderLayout.CENTER);
        summary.add(total);

        JPanel actions = new JPanel(new GridLayout(0, 1, 0, 8));
        actions.setOpaque(false);
        styleButton(checkoutButton, true);
        styleButton(clearButton, false);
        actions.add(checkoutButton);
        actions.add(clearButton);
        actions.add(label("Demo checkout only. No payment is taken.", 12, Font.PLAIN, MUTED));

        card.add(summary, BorderLayout.NORTH);
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private static JPanel amountRow(String text, JLabel amount) {
        JPanel row = new JPanel(new BorderLayout());
        row.setAlignmentX(LEFT_ALIGNMENT);
        row.setOpaque(false);
        row.add(label(text, 15, Font.PLAIN, MUTED), BorderLayout.LINE_START);
        row.add(amount, BorderLayout.LINE_END);
        return row;
    }

    private static JPanel card() {
        JPanel panel = new JPanel(new BorderLayout(0, 12));
        panel.setBackground(WHITE);
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(15, 17, 15, 17)));
        return panel;
    }

    private static JPanel stack() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        return panel;
    }

    private static JLabel label(String text, int size, int weight, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(new Font(Font.SANS_SERIF, weight, size));
        label.setForeground(color);
        return label;
    }

    private static void styleButton(JButton button, boolean primary) {
        button.setUI(new BasicButtonUI());
        button.setOpaque(true);
        button.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 14));
        button.setBackground(primary ? ORANGE : PAPER);
        button.setForeground(primary ? WHITE : INK);
        button.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(primary ? ORANGE : LINE),
                BorderFactory.createEmptyBorder(9, 13, 9, 13)));
    }

    private void resetCart(String message) {
        checkedOut = false;
        cart.clear();
        transactionId = UUID.randomUUID().toString();
        checkoutButton.setText("Complete checkout");
        refreshCart();
        setSearching(false);
        status.setText(message);
        skuField.requestFocusInWindow();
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
        quickButtons.forEach(button -> button.setEnabled(!searching));
        checkoutButton.setEnabled(!searching && !cart.isEmpty());
    }

    private void refreshCart() {
        rows.setRowCount(0);
        long total = 0;
        long count = 0;
        for (Map.Entry<String, CartLine> entry : cart.entrySet()) {
            CartLine line = entry.getValue();
            long lineTotal = (long) line.unitPriceCents * line.quantity;
            rows.addRow(new Object[]{line.name, entry.getKey(), line.quantity,
                    formatCents(line.unitPriceCents), formatCents(lineTotal)});
            count += line.quantity;
            total += lineTotal;
        }
        long taxCents = BigDecimal.valueOf(total).multiply(TAX_RATE)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        itemCount.setText(count + (count == 1 ? " item" : " items"));
        subtotal.setText(formatCents(total));
        tax.setText(formatCents(taxCents));
        totalDue.setText(formatCents(total + taxCents));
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
            JFrame window = new JFrame("Worksite Supply | Self-checkout");
            window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            PosDemo demo = new PosDemo(catalog, inventory);
            window.setContentPane(demo);
            window.pack();
            window.setLocationRelativeTo(null);
            window.setVisible(true);
            demo.skuField.requestFocusInWindow();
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
