package dev.shared.deeme.task.voucher.config;

import dev.shared.do_gamer.utils.ConfigHtmlInstructions;
import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Editor;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.api.config.annotations.Readonly;

@Configuration("deeme.voucher_redeemer")
public final class VoucherRedeemerConfig {

    @Option("deeme.voucher_redeemer.vouchers_url")
    public String vouchersUrl = "https://raw.githubusercontent.com/Darkbot-Plugins/SharedPlugin/main/vouchers.json";

    @Option("deeme.voucher_redeemer.state_file")
    public String stateFile = "vouchers.state.json";

    @Option("deeme.voucher_redeemer.check_interval")
    @Number(min = 1, max = 1440, step = 1)
    public int checkIntervalMinutes = 30;

    @Option("deeme.voucher_redeemer.retry_delay")
    @Number(min = 1, max = 1440, step = 1)
    public int retryDelayMinutes = 60;

    /**
     * Instructions block for the configuration panel.
     */
    public static class Instructions extends ConfigHtmlInstructions {
        @Override
        public String getEditorValue() {
            return buildList("Voucher file format:",
                    "JSON array of objects: code, start, end.",
                    "Dates use the yyyy-MM-dd format and are inclusive.",
                    "Example: [{\"code\":\"CODE\",\"start\":\"2026-01-01\",\"end\":\"2026-01-31\"]}",
                    "The voucher list is always downloaded from the GitHub URL.",
                    "Redeemed codes are stored locally in the configured state file.");
        }
    }

    @Option("")
    @Readonly
    @Editor(Instructions.class)
    public String instructions = null;
}
