package targetpruner.ui;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;

public final class MainTab extends JPanel {
    public MainTab() {
        super(new BorderLayout());
        add(new JLabel("No case open", SwingConstants.CENTER), BorderLayout.CENTER);
    }
}
