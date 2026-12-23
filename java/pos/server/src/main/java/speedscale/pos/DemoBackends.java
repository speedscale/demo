package speedscale.pos;

import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class DemoBackends {
    private DemoBackends() {}

    static HttpServer startCatalog(int port, Filter... filters) throws IOException {
        return start(port, "/items/", Map.of(
                "MUG-01", "name=Ceramic mug\nunitPriceCents=1250\n",
                "TOTE-01", "name=Canvas tote\nunitPriceCents=750\n",
                "LAMP-01", "name=Desk lamp\nunitPriceCents=3400\n",
                "TAPE-01", "name=25 ft. tape measure\nunitPriceCents=1297\n",
                "BITS-01", "name=Impact driver bit set\nunitPriceCents=1898\n",
                "GLOVE-01", "name=Work gloves\nunitPriceCents=1498\n"), filters);
    }

    static HttpServer startInventory(int port, Filter... filters) throws IOException {
        return start(port, "/stock/", Map.of(
                "MUG-01", "available=8\n",
                "TOTE-01", "available=2\n",
                "LAMP-01", "available=0\n",
                "TAPE-01", "available=10\n",
                "BITS-01", "available=5\n",
                "GLOVE-01", "available=8\n"), filters);
    }

    private static HttpServer start(int port, String prefix, Map<String, String> responses,
            Filter... filters)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        HttpContext context = server.createContext(prefix, exchange -> {
            String sku = exchange.getRequestURI().getPath().substring(prefix.length());
            String response = responses.get(sku);
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                respond(exchange, 405, "GET required\n");
            } else if (response == null) {
                respond(exchange, 404, "Unknown SKU\n");
            } else {
                respond(exchange, 200, response);
            }
        });
        context.getFilters().addAll(List.of(filters));
        server.start();
        return server;
    }

    private static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        try {
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream response = exchange.getResponseBody()) {
                response.write(body);
            }
        } finally {
            exchange.close();
        }
    }

    public static void main(String[] args) throws IOException {
        HttpServer catalog = startCatalog(8091);
        HttpServer inventory;
        try {
            inventory = startInventory(8092);
        } catch (IOException exception) {
            catalog.stop(0);
            throw exception;
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            inventory.stop(0);
            catalog.stop(0);
        }));
        System.out.println("Catalog   http://127.0.0.1:8091/items/MUG-01");
        System.out.println("Inventory http://127.0.0.1:8092/stock/MUG-01");
    }
}
