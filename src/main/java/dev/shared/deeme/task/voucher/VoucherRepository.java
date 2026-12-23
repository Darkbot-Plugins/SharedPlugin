package dev.shared.deeme.task.voucher;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Reads voucher definitions and persisted redemption state from disk.
 */
public final class VoucherRepository {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /**
     * Loads the voucher list from the given JSON file.
     * Accepts either a top-level array or an object with a "vouchers" array.
     */
    public List<Voucher> loadVouchers(Path path) throws IOException {
        List<Voucher> vouchers = new ArrayList<>();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            JsonArray array = this.extractArray(root);
            if (array == null) {
                return vouchers;
            }
            for (JsonElement element : array) {
                if (!element.isJsonObject()) {
                    continue;
                }
                Voucher voucher = this.parseVoucher(element.getAsJsonObject());
                if (voucher != null) {
                    vouchers.add(voucher);
                }
            }
        } catch (JsonParseException e) {
            throw new IOException("Invalid JSON in " + path + ": " + e.getMessage(), e);
        }
        return vouchers;
    }

    /**
     * Loads the redeemed codes map (code -> redemption date) from the state file,
     * returning an empty map when the file does not exist yet.
     */
    public Map<String, String> loadState(Path path) throws IOException {
        Map<String, String> state = new LinkedHashMap<>();
        if (!Files.exists(path)) {
            return state;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (root == null || !root.isJsonObject()) {
                return state;
            }
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    state.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        } catch (JsonParseException e) {
            throw new IOException("Invalid JSON in " + path + ": " + e.getMessage(), e);
        }
        return state;
    }

    /**
     * Persists the redeemed codes map to the state file.
     */
    public void saveState(Path path, Map<String, String> state) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            GSON.toJson(state, writer);
        }
    }

    private JsonArray extractArray(JsonElement root) {
        if (root == null) {
            return null;
        }
        if (root.isJsonArray()) {
            return root.getAsJsonArray();
        }
        if (root.isJsonObject()) {
            JsonElement vouchers = root.getAsJsonObject().get("vouchers");
            if (vouchers != null && vouchers.isJsonArray()) {
                return vouchers.getAsJsonArray();
            }
        }
        return null;
    }

    private Voucher parseVoucher(JsonObject object) {
        String code = this.readString(object, "code");
        if (code == null || code.isBlank()) {
            return null;
        }
        LocalDate start = this.readDate(object, "start");
        LocalDate end = this.readDate(object, "end");
        return new Voucher(code.trim(), start, end);
    }

    private String readString(JsonObject object, String member) {
        JsonElement element = object.get(member);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        return element.getAsString();
    }

    private LocalDate readDate(JsonObject object, String member) {
        String value = this.readString(object, member);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            System.out.println("VoucherRedeemer: Ignoring invalid '" + member + "' date '" + value + "'.");
            return null;
        }
    }
}
