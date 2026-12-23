package dev.shared.deeme.task.voucher;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import dev.shared.deeme.task.voucher.config.VoucherRedeemerConfig;
import dev.shared.do_gamer.utils.BackpageHelper;
import eu.darkbot.api.PluginAPI;
import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.extensions.Configurable;
import eu.darkbot.api.extensions.Feature;
import eu.darkbot.api.extensions.Task;

@Feature(name = "Voucher Redeemer", description = "Automatically redeems voucher codes from a JSON file when they become valid")
public final class VoucherRedeemer implements Task, Configurable<VoucherRedeemerConfig> {

    private static final String VOUCHERS_URL = "https://raw.githubusercontent.com/Darkbot-Plugins/SharedPlugin/main/vouchers.json";
    private static final String STATE_FILE = "vouchers.state.json";
    private static final String INDEX_INTERNAL_ES = "indexInternal.es";
    private static final String ACTION_EVOUCHER = "internalEvoucher";
    private static final String RELOAD_TOKEN_MARKER = "name=\"reloadToken\" value=\"";
    private static final String REDEEM_MARKER = "name=\"redeem\"";
    private static final String EVOUCHER_ERROR_MARKER = "id=\"eVoucher_error\"";
    private static final String EVOUCHER_SUCCESS_MARKER = "id=\"eVoucher_success\"";
    private static final long SUCCESS_DELAY_MS = 5_000L;

    private enum RedeemResult {
        REDEEMED,
        ALREADY_REDEEMED,
        FAILED
    }

    private VoucherRedeemerConfig config;
    private final BackpageHelper backpageHelper;
    private final VoucherRepository repository = new VoucherRepository();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Map<String, Long> failedAttempts = new HashMap<>();
    private final Map<String, String> unsavedRedemptions = new HashMap<>();

    private long nextActionTime = 0L;
    private String lastStatus = "";

    public VoucherRedeemer(PluginAPI api) {
        this.backpageHelper = new BackpageHelper(api);
    }

    @Override
    public void setConfig(ConfigSetting<VoucherRedeemerConfig> object) {
        this.config = object.getValue();
    }

    @Override
    public void onTickTask() {
        // All logic runs on the background tick
    }

    @Override
    public void onBackgroundTick() {
        if (this.config == null || !this.backpageHelper.isValid()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < this.nextActionTime) {
            return;
        }
        this.processVouchers(now);
    }

    private void processVouchers(long now) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Path statePath = Paths.get(STATE_FILE);

        List<Voucher> vouchers;
        Map<String, String> state;
        try {
            vouchers = this.fetchRemoteVouchers();
            state = this.repository.loadState(statePath);
        } catch (IOException e) {
            this.updateStatus("Could not read vouchers: " + e.getMessage());
            this.nextActionTime = now + this.intervalMs();
            return;
        }
        state.putAll(this.unsavedRedemptions);
        this.retryUnsavedState(statePath);

        long retryDelay = this.retryDelayMs();
        for (Voucher voucher : vouchers) {
            if (this.isPending(voucher, state, today, now, retryDelay)) {
                String code = voucher.getCode();
                RedeemResult result = this.redeem(voucher);
                if (result == RedeemResult.FAILED) {
                    this.failedAttempts.put(code, now);
                } else {
                    state.put(code, today.toString());
                    this.failedAttempts.remove(code);
                    try {
                        this.repository.markRedeemed(statePath, code, today.toString());
                        this.unsavedRedemptions.remove(code);
                    } catch (IOException e) {
                        this.unsavedRedemptions.put(code, today.toString());
                        this.updateStatus("Redeemed voucher " + code + " but could not save state: "
                                + e.getMessage());
                        this.nextActionTime = now + this.intervalMs();
                        return;
                    }
                    this.updateStatus(result == RedeemResult.REDEEMED
                            ? "Redeemed voucher " + code + "."
                            : "Voucher " + code + " was already redeemed.");
                    this.nextActionTime = System.currentTimeMillis() + SUCCESS_DELAY_MS;
                    return;
                }
            }
        }
        this.nextActionTime = now + this.intervalMs();
    }

    private boolean isPending(Voucher voucher, Map<String, String> state, LocalDate today,
            long now, long retryDelay) {
        String code = voucher.getCode();
        if (state.containsKey(code) || !voucher.isValidOn(today)) {
            return false;
        }
        Long lastFailure = this.failedAttempts.get(code);
        return lastFailure == null || now - lastFailure >= retryDelay;
    }

    private void retryUnsavedState(Path statePath) {
        if (this.unsavedRedemptions.isEmpty()) {
            return;
        }
        for (Iterator<Map.Entry<String, String>> iterator = this.unsavedRedemptions.entrySet().iterator();
                iterator.hasNext();) {
            Map.Entry<String, String> entry = iterator.next();
            try {
                this.repository.markRedeemed(statePath, entry.getKey(), entry.getValue());
                iterator.remove();
            } catch (IOException e) {
                this.updateStatus("Could not save state: " + e.getMessage());
                return;
            }
        }
    }

    private List<Voucher> fetchRemoteVouchers() throws IOException {
        String url = VOUCHERS_URL;
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "SharedPlugin")
                    .GET()
                    .build();
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid voucher URL: " + e.getMessage(), e);
        }
        try {
            HttpResponse<String> response = this.httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " from " + url);
            }
            return this.repository.parseVouchers(response.body(), url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Request interrupted", e);
        }
    }

    private RedeemResult redeem(Voucher voucher) {
        this.updateStatus("Redeeming voucher " + voucher.getCode() + "...");
        try {
            String html = this.fetchVoucherPage();
            String token = this.extractReloadToken(html);
            if (token == null) {
                this.updateStatus("Could not read reloadToken from the voucher page.");
                return RedeemResult.FAILED;
            }
            String redeemValue = this.extractRedeemValue(html);
            if (redeemValue == null) {
                this.updateStatus("Could not read the redeem button value from the voucher page.");
                return RedeemResult.FAILED;
            }
            String response = this.backpageHelper.postHttp(INDEX_INTERNAL_ES)
                    .setRawParam("action", ACTION_EVOUCHER)
                    .setParam("reloadToken", token)
                    .setParam("evoucher", voucher.getCode())
                    .setParam("redeem", redeemValue)
                    .setHeader("Referer", this.backpageHelper.referer(ACTION_EVOUCHER))
                    .getContent();
            return this.interpretResponse(voucher, response);
        } catch (IOException e) {
            this.updateStatus("Could not redeem voucher " + voucher.getCode() + ": " + e.getMessage());
            return RedeemResult.FAILED;
        }
    }

    private String fetchVoucherPage() throws IOException {
        return this.backpageHelper.getHttp(INDEX_INTERNAL_ES)
                .setRawParam("action", ACTION_EVOUCHER)
                .setHeader("Referer", this.backpageHelper.referer("internalStart"))
                .getContent();
    }

    private String extractReloadToken(String html) {
        if (html == null) {
            return null;
        }
        int start = html.indexOf(RELOAD_TOKEN_MARKER);
        if (start < 0) {
            return null;
        }
        int valueStart = start + RELOAD_TOKEN_MARKER.length();
        int end = html.indexOf('"', valueStart);
        return end < 0 ? null : html.substring(valueStart, end);
    }

    private String extractRedeemValue(String html) {
        if (html == null) {
            return null;
        }
        int marker = html.indexOf(REDEEM_MARKER);
        if (marker < 0) {
            return null;
        }
        int tagEnd = html.indexOf('>', marker);
        if (tagEnd < 0) {
            return null;
        }
        String tag = html.substring(marker, tagEnd);
        int valueStart = tag.indexOf("value=\"");
        if (valueStart < 0) {
            return null;
        }
        valueStart += "value=\"".length();
        int valueEnd = tag.indexOf('"', valueStart);
        if (valueEnd < 0) {
            return null;
        }
        return tag.substring(valueStart, valueEnd);
    }

    private RedeemResult interpretResponse(Voucher voucher, String response) {
        if (response == null || response.isBlank()) {
            this.updateStatus("Empty response while redeeming " + voucher.getCode() + ".");
            return RedeemResult.FAILED;
        }
        String error = this.extractVoucherError(response);
        if (error != null) {
            if (this.isAlreadyRedeemedError(error)) {
                return RedeemResult.ALREADY_REDEEMED;
            }
            this.updateStatus("Voucher " + voucher.getCode() + " not redeemed: " + error);
            return RedeemResult.FAILED;
        }
        if (!response.contains(EVOUCHER_SUCCESS_MARKER)) {
            this.updateStatus("Unexpected response while redeeming " + voucher.getCode() + ".");
            return RedeemResult.FAILED;
        }
        return RedeemResult.REDEEMED;
    }

    private boolean isAlreadyRedeemedError(String error) {
        String lower = error.toLowerCase();
        boolean already = lower.contains("ya") || lower.contains("already")
                || lower.contains("bereits");
        boolean used = lower.contains("canjead") || lower.contains("utilizad")
                || lower.contains("eingelöst") || lower.contains("eingeloest")
                || lower.contains("benutzt") || lower.contains("verwendet")
                || lower.contains("redeem") || lower.contains("used");
        return already && used;
    }

    private String extractVoucherError(String html) {
        int marker = html.indexOf(EVOUCHER_ERROR_MARKER);
        if (marker < 0) {
            return null;
        }
        int tagEnd = html.indexOf('>', marker);
        if (tagEnd < 0) {
            return "unknown error";
        }
        int divEnd = html.indexOf("</div>", tagEnd);
        if (divEnd < 0) {
            return "unknown error";
        }
        return html.substring(tagEnd + 1, divEnd).replaceAll("<[^>]*>", " ").trim();
    }

    private long intervalMs() {
        return this.config.checkIntervalMinutes * 60_000L;
    }

    private long retryDelayMs() {
        return this.config.retryDelayMinutes * 60_000L;
    }

    private void updateStatus(String message) {
        if (message.equals(this.lastStatus)) {
            return;
        }
        this.lastStatus = message;
        System.out.println("VoucherRedeemer: " + message);
    }
}
