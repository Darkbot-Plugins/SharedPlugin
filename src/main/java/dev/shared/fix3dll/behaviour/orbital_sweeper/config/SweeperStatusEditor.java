package dev.shared.fix3dll.behaviour.orbital_sweeper.config;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;

import dev.shared.fix3dll.behaviour.orbital_sweeper.SweeperSchedule;

import eu.darkbot.api.config.ConfigSetting;
import eu.darkbot.api.config.util.OptionEditor;

/**
 * Renders the read-only status row of the settings: the module state as of the last check and
 * when the next check will run.
 *
 * <p>The row is backed by a setting that never holds a value. Its content is produced from
 * {@link SweeperSchedule} each time the row is drawn, so it is always current and is never
 * written to the configuration file.
 */
public final class SweeperStatusEditor implements OptionEditor<String> {
    private static final String BULLET = "&bull; ";

    private final SweeperSchedule schedule;

    public SweeperStatusEditor(final SweeperSchedule schedule) {
        this.schedule = schedule;
    }

    /**
     * Builds the status as a bulleted list: the module state in a few short lines, followed by
     * the time of the next check.
     * @param setting the placeholder setting this editor is attached to; unused
     * @return a label showing the current status
     */
    @Override
    public JComponent getEditorComponent(final ConfigSetting<String> setting) {
        StringBuilder html = new StringBuilder("<html>");
        for (String line : this.schedule.describeState()) {
            html.append(BULLET).append(line).append("<br>");
        }
        html.append(BULLET).append("Next check: ").append(this.schedule.describeNextCheck()).append("</html>");
        JLabel label = new JLabel(html.toString());
        label.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        return label;
    }

    /**
     * @return always {@code null}: the row is display-only and has no value to store
     */
    @Override
    public String getEditorValue() {
        return null;
    }
}
