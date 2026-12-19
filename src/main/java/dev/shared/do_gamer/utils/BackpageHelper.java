package dev.shared.do_gamer.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import com.github.manolo8.darkbot.backpage.BackpageManager;
import com.github.manolo8.darkbot.backpage.HangarManager;
import com.github.manolo8.darkbot.backpage.hangar.HangarResponse;
import com.github.manolo8.darkbot.backpage.hangar.Ret;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import eu.darkbot.api.PluginAPI;
import eu.darkbot.util.IOUtils;
import eu.darkbot.util.http.Http;

public final class BackpageHelper {
    private final BackpageManager instance;
    private static final String INTERNAL_DOCK = "internalDock";
    private static final String INTERNAL_START = "internalStart";
    private static final String INDEX_INTERNAL_ES = "indexInternal.es";
    private static final String SHOP_PATH = "ajax/shop.php";
    private static final String INVENTORY_PATH = "flashAPI/inventory.php";
    private static final String ACTION = "action";
    private long lastHangarDataUpdate = 0;
    // Written on the background thread, read on the bot's tick
    private volatile long nextHangarChange = 0;
    private volatile String lastHangarChangeError = "";
    private volatile int lastAcceptedHangarId = 0;
    private volatile long lastAcceptedHangarTime = 0;
    private final AtomicReference<HangarChangeRequest> queuedHangarChange = new AtomicReference<>();

    /**
     * State of a hangar change queued with queueHangarChange.
     */
    public enum HangarChangeState {
        QUEUED, ACCEPTED, FAILED
    }

    /**
     * A hangar change sent on the background thread, so the bot's tick doesn't wait for the website.
     */
    public static final class HangarChangeRequest {
        private final int hangarId;
        private volatile HangarChangeState state = HangarChangeState.QUEUED;

        private HangarChangeRequest(int hangarId) {
            this.hangarId = hangarId;
        }

        public HangarChangeState getState() {
            return this.state;
        }
    }

    public BackpageHelper(PluginAPI api) {
        this.instance = api.requireInstance(BackpageManager.class);
    }

    public BackpageManager getInstance() {
        return this.instance;
    }

    public HangarManager getHangarManager() {
        return this.getInstance().hangarManager;
    }

    /**
     * Refreshes the hangar list and the active hangar data if older than the
     * given expiry time.
     */
    public void updateHangarData(long expiryTime) {
        if (System.currentTimeMillis() <= this.lastHangarDataUpdate + expiryTime) {
            return;
        }
        try {
            // updateCurrentHangar only fetches the hangar list when it is null
            this.getHangarManager().updateHangarList();
            this.getHangarManager().updateCurrentHangar();
            this.lastHangarDataUpdate = System.currentTimeMillis();
        } catch (Exception e) {
            System.out.println("BackpageHelper: Could not update hangar data: " + e.getMessage());
        }
    }

    /**
     * Returns the "ret" payload of the active hangar, or null if not loaded yet.
     */
    public Ret getCurrentHangarRet() {
        HangarResponse hangar = this.getHangarManager().getCurrentHangar();
        if (hangar == null || hangar.getData() == null) {
            return null;
        }
        return hangar.getData().getRet();
    }

    /**
     * Returns the ID of the active hangar, or 0 if the hangar list is not loaded.
     */
    public int getActiveHangarId() {
        return this.getHangarManager().getCurrentHangarId();
    }

    /**
     * Checks if a hangar change can be requested now (at most one request every 12 seconds).
     */
    public boolean canChangeHangar() {
        return this.nextHangarChange <= System.currentTimeMillis();
    }

    /**
     * Checks if the server accepted a change to the given hangar within the last maxAgeMs.
     */
    public boolean wasHangarChangeAccepted(int hangarId, long maxAgeMs) {
        return this.lastAcceptedHangarId == hangarId
                && System.currentTimeMillis() - this.lastAcceptedHangarTime <= maxAgeMs;
    }

    /**
     * Returns why the last hangar change request failed, or "" if it didn't.
     */
    public String getLastHangarChangeError() {
        return this.lastHangarChangeError;
    }

    /**
     * Queues a request to activate the given hangar. sendQueuedHangarChange sends it on the
     * background thread; the returned request tells when it is answered. A newer request
     * replaces one that is not sent yet.
     */
    public HangarChangeRequest queueHangarChange(int hangarId) {
        HangarChangeRequest request = new HangarChangeRequest(hangarId);
        this.queuedHangarChange.set(request);
        return request;
    }

    /**
     * Sends the queued hangar change, if any. Call it on the background thread
     * (onBackgroundTick): it waits for the website's answer.
     */
    public void sendQueuedHangarChange() {
        HangarChangeRequest request = this.queuedHangarChange.getAndSet(null);
        if (request != null) {
            request.state = this.changeHangar(request.hangarId) ? HangarChangeState.ACCEPTED
                    : HangarChangeState.FAILED;
        }
    }

    /**
     * Requests to activate the given hangar and waits for the website's answer. The ship
     * must be in a base or disconnected.
     */
    public boolean changeHangar(int hangarId) {
        int activeHangarId = this.getActiveHangarId();
        String notSent = this.changeHangarBlocker(activeHangarId);
        if (notSent != null) {
            if (this.canChangeHangar()) {
                this.nextHangarChange = System.currentTimeMillis() + 5_000; // Don't ask again at once
            }
            return this.hangarChangeFailed("Ship switch not requested: " + notSent,
                    "the request was not sent: " + notSent);
        }

        String response;
        try {
            response = this.postActivateShip(activeHangarId, hangarId);
        } catch (IOException | RuntimeException e) {
            this.nextHangarChange = System.currentTimeMillis() + 5_000;
            return this.hangarChangeFailed("Ship switch request failed: " + e.getMessage(),
                    "the request failed: " + e.getMessage());
        }

        if (response != null && response.contains("\"isError\":0")) {
            this.lastHangarChangeError = "";
            this.lastAcceptedHangarTime = System.currentTimeMillis();
            this.lastAcceptedHangarId = hangarId;
            return true;
        }
        String message = this.serverMessage(response);
        return this.hangarChangeFailed("The game server refused the ship switch: " + message,
                "the game server said: " + message.replaceAll("[.\\s]+$", ""));
    }

    /**
     * Logs a failed hangar change and keeps its reason for getLastHangarChangeError.
     */
    private boolean hangarChangeFailed(String logLine, String reason) {
        System.out.println(logLine);
        this.lastHangarChangeError = reason;
        return false;
    }

    /**
     * Returns the error message of the server's answer, or the answer itself if it has none.
     */
    private String serverMessage(String response) {
        if (response == null || response.isBlank()) {
            return "no answer";
        }
        try {
            JsonObject error = this.parseJson(response, "error");
            JsonElement message = error != null ? error.get("message") : null;
            if (message != null && message.isJsonPrimitive()) {
                return message.getAsString();
            }
        } catch (JsonParseException | IllegalStateException e) {
            // Not a JSON object: show the answer as it is
        }
        return shortText(response, 300);
    }

    /**
     * Sends the activateShip request and returns the decoded response.
     */
    private String postActivateShip(int activeHangarId, int hangarId) throws IOException {
        JsonObject hangarObj = new JsonObject();
        hangarObj.addProperty("hi", activeHangarId);
        hangarObj.addProperty("hangarId", hangarId);
        JsonObject paramObj = new JsonObject();
        paramObj.add("params", hangarObj);

        String params = Base64.getEncoder()
                .encodeToString(paramObj.toString().getBytes(StandardCharsets.UTF_8));
        return this.postHttp(INVENTORY_PATH)
                .addSupplier(() -> this.nextHangarChange = System.currentTimeMillis() + 12_000)
                .setRawParam(ACTION, "activateShip")
                .setParam("params", params)
                .consumeInputStream(in -> IOUtils.read(Base64.getDecoder().wrap(in)));
    }

    /**
     * Returns why a hangar change can't be requested now, or null if it can.
     */
    private String changeHangarBlocker(int activeHangarId) {
        if (this.nextHangarChange > System.currentTimeMillis()) {
            return "the previous request was only a few seconds ago";
        }
        if (activeHangarId == 0) {
            return "the hangar list is not loaded yet";
        }
        if (!this.isValid()) {
            return "the bot is not logged in to the game website yet, SID status "
                    + this.getInstance().getSidStatus();
        }
        return null;
    }

    /**
     * Returns the text on one line, cut to at most maxLength characters.
     */
    private static String shortText(String text, int maxLength) {
        String line = text.replaceAll("\\s+", " ").trim();
        return line.length() <= maxLength ? line : line.substring(0, maxLength) + "...";
    }

    /**
     * Checks if the BackpageManager instance is valid and has a valid SID status.
     */
    public boolean isValid() {
        return this.getInstance().isInstanceValid() && this.getInstance().getSidStatus().contains("OK");
    }

    /**
     * Parses the given JSON string into a JsonObject.
     */
    public JsonObject parseJson(String json) {
        return this.parseJson(json, null);
    }

    /**
     * Parses the given JSON string into a JsonObject and optionally extracts a
     * member by name.
     */
    public JsonObject parseJson(String json, String memberName) {
        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
        if (memberName == null) {
            return parsed;
        }

        JsonElement itemDataElement = parsed.get(memberName);
        if (itemDataElement == null || itemDataElement.isJsonNull() || !itemDataElement.isJsonObject()) {
            return null;
        }
        return itemDataElement.getAsJsonObject();
    }

    /**
     * Extracts the itemData object from the raw shop page HTML.
     */
    public JsonObject parseShopItemData(String html) {
        String json = this.extractShopParametersJson(html);
        if (json == null) {
            return null;
        }
        return this.parseJson(json, "itemData");
    }

    /**
     * Finds and returns the outermost JSON object following "Shop.Parameters" in
     * the HTML.
     */
    private String extractShopParametersJson(String html) {
        if (html == null) {
            return null;
        }

        int start = html.indexOf("Shop.Parameters");
        if (start < 0) {
            return null;
        }

        int braceStart = html.indexOf("{", start);
        if (braceStart < 0) {
            return null;
        }

        int depth = 0;
        for (int i = braceStart; i < html.length(); i++) {
            char c = html.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return html.substring(braceStart, i + 1);
                }
            }
        }
        return null;
    }

    public Http getHttp(String path) {
        return this.getInstance().getHttp(path);
    }

    public Http postHttp(String path) {
        return this.getInstance().postHttp(path);
    }

    /**
     * Performs a GET request for the shop page.
     */
    public String fetchShopPage(String page) throws IOException {
        return this.getHttp(INDEX_INTERNAL_ES)
                .setRawParam(ACTION, INTERNAL_DOCK)
                .setRawParam("tpl", INTERNAL_DOCK + page)
                .setHeader("Referer", this.referer(INTERNAL_START))
                .getContent();
    }

    /**
     * Performs a POST request to purchase an item from the shop.
     */
    public void purchaseShopItem(String page, String category, String itemId, int amount) throws IOException {
        this.postHttp(SHOP_PATH)
                .setRawParam(ACTION, "purchase")
                .setRawParam("category", category)
                .setRawParam("itemId", itemId)
                .setRawParam("amount", amount)
                .setRawParam("level", "")
                .setRawParam("selectedName", "")
                .setHeader("Referer", this.referer(INTERNAL_DOCK, INTERNAL_DOCK + page))
                .getContent();
    }

    /**
     * Constructs a referer URL.
     */
    public String referer(String action, String tpl) {
        StringBuilder builder = new StringBuilder();
        builder.append(this.getInstance().getInstanceURI())
                .append(INDEX_INTERNAL_ES)
                .append("?action=")
                .append(action);
        if (tpl != null) {
            builder.append("&tpl=").append(tpl);
        }
        return builder.toString();
    }

    /**
     * Overloaded method to construct a referer URL without a tpl parameter.
     */
    public String referer(String action) {
        return this.referer(action, null);
    }
}
