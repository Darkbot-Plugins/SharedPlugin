package dev.shared.deeme.task.voucher.config;

import dev.shared.do_gamer.utils.ConfigHtmlInstructions;
import eu.darkbot.api.config.annotations.Configuration;
import eu.darkbot.api.config.annotations.Editor;
import eu.darkbot.api.config.annotations.Number;
import eu.darkbot.api.config.annotations.Option;
import eu.darkbot.api.config.annotations.Readonly;

@Configuration("deeme.voucher_redeemer")
public final class VoucherRedeemerConfig {

    @Option("deeme.voucher_redeemer.vouchers_file")
    public String vouchersFile = "vouchers.json";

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
                    "Example: [{\"code\":\"CODE\",\"start\":\"2026-01-01\",\"end\":\"2026-01-31\"}]",
                    "Redeemed codes are stored next to the vouchers file with a .state.json suffix.");
        }
    }

    @Option("")
    @Readonly
    @Editor(Instructions.class)
    public String instructions = null;
}
