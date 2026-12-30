package speedscale.pos;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextField;

import static speedscale.pos.PosDemoTest.find;
import static speedscale.pos.PosDemoTest.onEdt;
import static speedscale.pos.PosDemoTest.waitForLookup;

/** Drives the same Swing panel for unattended capture and Robot Framework. */
public final class SwingDriver {
    public static void main(String[] args) throws Exception {
        PosDemo app = onEdt(() -> new PosDemo(
                URI.create("http://catalog.checkout.test:8091"),
                URI.create("http://inventory.checkout.test:8092")));
        JTextField sku = find(app, "skuField", JTextField.class);
        JButton add = find(app, "addItemButton", JButton.class);
        JLabel subtotal = find(app, "subtotalLabel", JLabel.class);
        JLabel total = find(app, "totalLabel", JLabel.class);
        JLabel status = find(app, "statusLabel", JLabel.class);
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("READY");
        for (String line; (line = input.readLine()) != null;) {
            String[] fields = line.split(" ", 2);
            JButton button = find(app, fields[0], JButton.class);
            onEdt(() -> {
                if (!button.isEnabled()) {
                    throw new IllegalStateException("Disabled button " + fields[0]);
                }
                if (fields.length == 2) {
                    sku.setText(fields[1]);
                }
                button.doClick(90);
                return null;
            });
            if (!fields[0].equals("checkoutButton")) {
                waitForLookup(add, fields[0]);
            }
            System.out.println(onEdt(() -> String.join("|",
                    subtotal.getText(), total.getText(), status.getText())));
        }
    }
}
