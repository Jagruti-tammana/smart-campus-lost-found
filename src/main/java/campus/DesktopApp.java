package campus;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** Desktop-only API client. No JDBC connection, stored credentials, or persisted session. */
public final class DesktopApp {
    private static final Color NAVY = new Color(24, 46, 72);
    private static final Color TEAL = new Color(0, 116, 115);
    private static final Color BACKGROUND = new Color(244, 247, 251);
    private static final Color MUTED = new Color(80, 96, 114);
    private static final String[] CATEGORIES = {"Electronics", "ID Cards", "Books", "Keys", "Bags", "Wallets", "Clothing", "Other"};
    private static final Gson GSON = new Gson();
    private final JFrame frame = new JFrame("Campus Loop | Lost & Found");
    private final JPanel root = new JPanel(new BorderLayout());
    private final JLabel feedback = new JLabel("Ready. Connect to your campus server to begin.");
    private final JProgressBar progress = new JProgressBar();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private String serverUrl;
    private String token;
    private JsonObject user;
    private int sessionVersion;
    private int detailVersion;
    private int statsVersion;
    private int activeRequests;
    private JTabbedPane tabs;
    private ReportList browse;
    private ReportList own;
    private ReportList moderation;
    private ClaimsPanel claims;
    private UsersPanel users;
    private AuditPanel audit;
    private static final String[] STAT_KEYS = {"open", "claimed", "returned", "legacyResolved", "resolved", "myReports", "myClaims", "pending"};
    private final JLabel[] statValues = new JLabel[STAT_KEYS.length];

    public static void main(String[] args) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("DesktopApp requires a graphical desktop. Start campus.Server for the browser application.");
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
            catch (Exception ignored) { /* Swing's built-in fallback remains available. */ }
            UIManager.put("Label.font", new Font(Font.SANS_SERIF, Font.PLAIN, 13));
            UIManager.put("Button.font", new Font(Font.SANS_SERIF, Font.PLAIN, 13));
            UIManager.put("Table.rowHeight", 30);
            new DesktopApp(args.length > 0 ? args[0] : "http://localhost:8080").show();
        });
    }

    private DesktopApp(String initialUrl) {
        serverUrl = initialUrl;
        root.setBackground(BACKGROUND);
        JPanel status = new JPanel(new BorderLayout(12, 0));
        status.setBorder(new EmptyBorder(8, 16, 8, 16));
        feedback.setForeground(MUTED);
        progress.setPreferredSize(new Dimension(110, 13));
        progress.setIndeterminate(true);
        progress.setVisible(false);
        status.add(feedback, BorderLayout.CENTER);
        status.add(progress, BorderLayout.EAST);
        frame.setLayout(new BorderLayout());
        frame.add(root, BorderLayout.CENTER);
        frame.add(status, BorderLayout.SOUTH);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent e) {
                // Tokens are only held in process memory; no password or token is written to disk.
                sessionVersion++;
                token = null;
                user = null;
            }
        });
        frame.setMinimumSize(new Dimension(980, 700));
        frame.setSize(1200, 820);
        frame.setLocationRelativeTo(null);
        showAuthentication();
    }

    private void show() { frame.setVisible(true); }

    private void showAuthentication() {
        root.removeAll();
        JPanel banner = new JPanel(new BorderLayout(8, 8));
        banner.setBackground(NAVY);
        banner.setBorder(new EmptyBorder(28, 30, 28, 30));
        JLabel title = new JLabel("Campus Loop");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 30));
        title.setForeground(Color.WHITE);
        JLabel subtitle = new JLabel("Lost something? Found something? Bring it back to its owner.");
        subtitle.setForeground(new Color(213, 230, 240));
        banner.add(title, BorderLayout.NORTH);
        banner.add(subtitle, BorderLayout.CENTER);
        root.add(banner, BorderLayout.NORTH);

        JPanel center = padded(new BorderLayout(16, 16));
        JPanel connection = new JPanel(new BorderLayout(8, 8));
        connection.setBorder(BorderFactory.createTitledBorder("Campus server"));
        JTextField address = field(serverUrl, "Server URL, such as http://localhost:8080");
        JButton health = new JButton("Check connection");
        connection.add(address, BorderLayout.CENTER);
        connection.add(health, BorderLayout.EAST);
        JLabel security = new JLabel("Use HTTPS for remote servers. Your password and session are never saved on this device.");
        security.setForeground(MUTED);
        connection.add(security, BorderLayout.SOUTH);
        center.add(connection, BorderLayout.NORTH);
        health.addActionListener(e -> {
            if (!setServer(address.getText())) return;
            request("GET", "/api/health", null, data ->
                    notice("Connected — storage: " + text(data, "storage") + ", status: " + text(data, "status")), health);
        });

        JTabbedPane account = new JTabbedPane();
        account.addTab("Sign in", authenticationForm(false, address));
        account.addTab("Create account", authenticationForm(true, address));
        center.add(account, BorderLayout.CENTER);
        JTextArea note = readOnly("Reports are reviewed before appearing in Browse. Claim evidence is private to you, the report owner, and administrators. Never put passwords, full ID numbers, or other sensitive details in public reports.");
        note.setBorder(new EmptyBorder(12, 4, 0, 4));
        center.add(note, BorderLayout.SOUTH);
        root.add(center, BorderLayout.CENTER);
        redraw();
    }

    private JPanel authenticationForm(boolean register, JTextField address) {
        JPanel outer = padded(new BorderLayout());
        JPanel form = new JPanel(new GridBagLayout());
        JTextField name = field("", "Your name");
        JTextField email = field("", "Email address");
        JPasswordField password = new JPasswordField(28);
        password.getAccessibleContext().setAccessibleName("Password");
        password.setToolTipText("10–128 characters");
        int row = 0;
        if (register) row = addRow(form, row, "Name", name);
        row = addRow(form, row, "Email", email);
        row = addRow(form, row, "Password", password);
        JLabel hint = new JLabel(register ? "Password: 10–128 characters. Accounts start as ordinary users." : "Use your campus Lost & Found account.");
        hint.setForeground(MUTED);
        row = addRow(form, row, "", hint);
        JButton submit = primary(register ? "Create account" : "Sign in");
        addRow(form, row, "", submit);
        Runnable authenticate = () -> {
            if (!setServer(address.getText())) return;
            char[] chars = password.getPassword();
            String secret = new String(chars);
            Arrays.fill(chars, '\0');
            if (email.getText().isBlank() || secret.isEmpty() || (register && name.getText().isBlank())) {
                problem("Complete all account fields."); return;
            }
            if (register && (secret.length() < 10 || secret.length() > 128)) {
                problem("Choose a password of 10–128 characters."); return;
            }
            JsonObject body = new JsonObject();
            body.addProperty("email", email.getText().trim());
            body.addProperty("password", secret);
            if (register) body.addProperty("name", name.getText().trim());
            request("POST", register ? "/api/auth/register" : "/api/auth/login", body, data -> {
                String receivedToken = text(data, "token");
                if (receivedToken.isBlank() || !data.has("user") || !data.get("user").isJsonObject()) {
                    problem("The server did not return a valid account session."); return;
                }
                password.setText("");
                token = receivedToken;
                user = data.getAsJsonObject("user");
                sessionVersion++;
                showWorkspace();
                notice(register ? "Account created. You are signed in." : "Signed in.");
            }, submit);
        };
        submit.addActionListener(e -> authenticate.run());
        password.addActionListener(e -> { if (submit.isEnabled()) authenticate.run(); });
        email.addActionListener(e -> password.requestFocusInWindow());
        outer.add(form, BorderLayout.NORTH);
        return outer;
    }

    private boolean setServer(String raw) {
        try {
            String normalized = raw.trim().replaceAll("/+$", "");
            URI uri = URI.create(normalized);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) ||
                    uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null ||
                    uri.getRawFragment() != null || (uri.getPath() != null && !uri.getPath().isEmpty())) {
                throw new IllegalArgumentException();
            }
            serverUrl = normalized;
            return true;
        } catch (IllegalArgumentException e) {
            problem("Enter a server origin only, for example http://localhost:8080 or https://campus.example.edu (no path or credentials).");
            return false;
        }
    }

    private void showWorkspace() {
        root.removeAll();
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setBorder(new EmptyBorder(18, 22, 18, 22));
        header.setBackground(NAVY);
        JLabel title = new JLabel("Campus Loop  /  Lost & Found");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 21));
        title.setForeground(Color.WHITE);
        JPanel account = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        account.setOpaque(false);
        JLabel identity = new JLabel("Account: " + text(user, "name") + " · " + text(user, "role"));
        identity.setForeground(Color.WHITE);
        JButton signout = new JButton("Sign out / change server");
        signout.addActionListener(e -> logout());
        account.add(identity);
        account.add(signout);
        header.add(title, BorderLayout.WEST);
        header.add(account, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);

        tabs = new JTabbedPane();
        tabs.setBorder(new EmptyBorder(10, 12, 10, 12));
        tabs.addTab("Overview", overview());
        browse = new ReportList(false, false);
        own = new ReportList(true, false);
        claims = new ClaimsPanel();
        tabs.addTab("Browse reports", browse);
        tabs.addTab("Report an item", reportForm());
        tabs.addTab("My reports & matches", own);
        tabs.addTab("Private claims", claims);
        if (isAdmin()) {
            moderation = new ReportList(false, true);
            users = new UsersPanel();
            audit = new AuditPanel();
            tabs.addTab("Moderation", moderation);
            tabs.addTab("Users", users);
            tabs.addTab("Audit log", audit);
        }
        tabs.addChangeListener(e -> {
            Component selected = tabs.getSelectedComponent();
            if (selected instanceof Refreshable refreshable) refreshable.refresh();
            else if (tabs.getSelectedIndex() == 0) refreshStats();
        });
        root.add(tabs, BorderLayout.CENTER);
        redraw();
        refreshStats();
    }

    private JPanel overview() {
        JPanel panel = padded(new BorderLayout(16, 18));
        JPanel intro = new JPanel(new BorderLayout(8, 8));
        JLabel heading = new JLabel("A small action. A happy reunion.");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 26));
        heading.setForeground(NAVY);
        intro.add(heading, BorderLayout.NORTH);
        intro.add(new JLabel("Connected to: " + serverUrl), BorderLayout.SOUTH);
        panel.add(intro, BorderLayout.NORTH);
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        JPanel cards = new JPanel(new GridLayout(2, 4, 12, 10));
        String[] titles = {"Open reports", "Claimed · awaiting handover", "Returned / recovered", "Resolved · legacy", "Completed · returned + legacy", "My reports", "My claims", isAdmin() ? "Pending review" : "My pending review"};
        for (int i = 0; i < titles.length; i++) {
            JPanel card = new JPanel(new BorderLayout(0, 10));
            card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(219, 228, 236)), new EmptyBorder(18, 16, 18, 16)));
            card.setBackground(Color.WHITE);
            statValues[i] = new JLabel("—");
            statValues[i].setFont(statValues[i].getFont().deriveFont(Font.BOLD, 30));
            statValues[i].setForeground(TEAL);
            card.add(new JLabel(titles[i]), BorderLayout.NORTH);
            card.add(statValues[i], BorderLayout.CENTER);
            cards.add(card);
        }
        cards.setMaximumSize(new Dimension(Integer.MAX_VALUE, 230));
        content.add(cards);
        content.add(Box.createVerticalStrut(24));
        JTextArea guidance = readOnly("1  Browse open reports using keyword, category, and lost/found filters.\n\n2  Submit a report with a helpful description, date, and location. Reports start as Pending review until an administrator reviews them.\n\n3  Open one of your reports to see opposite-kind match suggestions. These are deterministic similarity suggestions, not proof of ownership.\n\n4  If an item is yours, submit private evidence from its detail view. Only the report owner or an administrator can approve a claim, and nobody may approve their own claim.\n\n5  Check Private claims for your submissions and requests on your reports. Approval marks ownership as claimed and rejects competing pending claims; it does not confirm handover. After the item is actually returned or recovered, the owner, administrator, or approved claimant must explicitly confirm it. Legacy resolved records do not prove handover.");
        guidance.setFont(guidance.getFont().deriveFont(15f));
        guidance.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(guidance);
        panel.add(content, BorderLayout.CENTER);
        JButton refresh = new JButton("Refresh overview");
        refresh.addActionListener(e -> refreshStats());
        panel.add(refresh, BorderLayout.SOUTH);
        return panel;
    }

    private void refreshStats() {
        int invocation = ++statsVersion;
        request("GET", "/api/stats", null, data -> {
            if (invocation != statsVersion) return;
            for (int i = 0; i < STAT_KEYS.length; i++) statValues[i].setText(text(data, STAT_KEYS[i]));
            notice("Overview updated.");
        });
    }

    private JPanel reportForm() {
        JPanel panel = padded(new BorderLayout(12, 12));
        JTextArea explanation = readOnly("Create a lost or found report. Public reports must not contain sensitive identity details. An administrator will review your report before it is visible to others.");
        panel.add(explanation, BorderLayout.NORTH);
        JPanel form = new JPanel(new GridBagLayout());
        JComboBox<String> kind = new JComboBox<>(new String[]{"LOST", "FOUND"});
        JTextField title = field("", "Short item title");
        JComboBox<String> category = new JComboBox<>(CATEGORIES);
        JTextField location = field("", "Where was the item lost or found?");
        JTextField date = field(LocalDate.now().toString(), "Date in YYYY-MM-DD format (not in the future)");
        JTextArea description = inputArea(7);
        int row = addRow(form, 0, "Report type", kind);
        row = addRow(form, row, "Title", title);
        row = addRow(form, row, "Category", category);
        row = addRow(form, row, "Location", location);
        row = addRow(form, row, "Event date", date);
        row = addRow(form, row, "Description", new JScrollPane(description));
        JButton submit = primary("Submit for review");
        addRow(form, row, "", submit);
        submit.addActionListener(e -> {
            if (title.getText().isBlank() || location.getText().isBlank() || description.getText().isBlank()) {
                problem("Provide a title, location, and description."); return;
            }
            try {
                if (LocalDate.parse(date.getText().trim()).isAfter(LocalDate.now())) {
                    problem("The event date cannot be in the future."); return;
                }
            } catch (DateTimeParseException ex) {
                problem("Use a valid event date in YYYY-MM-DD format."); return;
            }
            JsonObject body = new JsonObject();
            body.addProperty("kind", selected(kind));
            body.addProperty("title", title.getText().trim());
            body.addProperty("description", description.getText().trim());
            body.addProperty("category", selected(category));
            body.addProperty("location", location.getText().trim());
            body.addProperty("eventDate", date.getText().trim());
            request("POST", "/api/reports", body, data -> {
                JsonObject report = data.getAsJsonObject("report");
                title.setText(""); description.setText(""); location.setText(""); date.setText(LocalDate.now().toString());
                notice("Report #" + text(report, "id") + " created. Status: " + reportStatusLabel(text(report, "status")) + ".");
                JOptionPane.showMessageDialog(frame, "Your report was saved with status " + reportStatusLabel(text(report, "status")) + ".\nYou can find it in My reports & matches.", "Report submitted", JOptionPane.INFORMATION_MESSAGE);
                tabs.setSelectedComponent(own);
            }, submit);
        });
        panel.add(new JScrollPane(form), BorderLayout.CENTER);
        return panel;
    }

    private interface Refreshable { void refresh(); }

    private final class ReportList extends JPanel implements Refreshable {
        private final boolean mine;
        private final boolean admin;
        private final JTextField query = field("", "Search reports by keyword");
        private final JComboBox<String> category = new JComboBox<>(prepend("All categories", CATEGORIES));
        private final JComboBox<String> kind = new JComboBox<>(new String[]{"All types", "LOST", "FOUND"});
        private final JComboBox<String> status;
        private final JButton search = new JButton("Search / refresh");
        private final JButton previous = new JButton("Previous");
        private final JButton next = new JButton("Next");
        private final JLabel pageInfo = new JLabel("Not loaded yet");
        private final DefaultTableModel model = model("ID", "Type", "Title", "Category", "Location", "Event date", "Status", "Owner");
        private final JTable table = table(model);
        private final List<JsonObject> rows = new ArrayList<>();
        private int offset;
        private int serial;
        ReportList(boolean mine, boolean admin) {
            super(new BorderLayout(10, 10));
            this.mine = mine; this.admin = admin;
            setBorder(new EmptyBorder(16, 16, 16, 16));
            status = new JComboBox<>(reportStatusOptions(mine || admin));
            status.setRenderer(statusRenderer(false));
            if (admin) status.setSelectedItem("PENDING");
            else if (!mine) status.setSelectedItem("OPEN");
            JPanel filters = new JPanel(new GridBagLayout());
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = 0; c.insets = new Insets(0, 0, 8, 8); c.fill = GridBagConstraints.HORIZONTAL;
            c.gridx = 0; c.weightx = 1; filters.add(query, c);
            c.weightx = 0; c.gridx++; filters.add(category, c);
            c.gridx++; filters.add(kind, c); c.gridx++; filters.add(status, c); c.gridx++; filters.add(search, c);
            JLabel hint = new JLabel(admin ? "Pending reports require review. Open a report to approve or reject it." : mine ? "All your statuses are included. Open a report for details, confirmed return/recovery, and match suggestions." : "Browse reviewed reports. No open items? Try other statuses; your pending reports appear in My reports & matches.");
            c.gridx = 0; c.gridy = 1; c.gridwidth = 5; filters.add(hint, c);
            add(filters, BorderLayout.NORTH);
            add(new JScrollPane(table), BorderLayout.CENTER);
            JPanel footer = new JPanel(new BorderLayout());
            JPanel paging = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            paging.add(previous); paging.add(next); paging.add(pageInfo);
            JButton open = primary("Open selected report");
            footer.add(paging, BorderLayout.WEST); footer.add(open, BorderLayout.EAST);
            add(footer, BorderLayout.SOUTH);
            previous.setEnabled(false); next.setEnabled(false);
            search.addActionListener(e -> { offset = 0; refresh(); });
            query.addActionListener(e -> { offset = 0; refresh(); });
            previous.addActionListener(e -> { offset = Math.max(0, offset - 50); refresh(); });
            next.addActionListener(e -> { offset += 50; refresh(); });
            open.addActionListener(e -> openSelected());
            table.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2) openSelected(); }
            });
            table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("ENTER"), "openReport");
            table.getActionMap().put("openReport", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) { openSelected(); }
            });
        }
        private void openSelected() {
            JsonObject selected = selectedRow(table, rows);
            if (selected != null) loadDetail(number(selected, "id"));
        }
        @Override public void refresh() {
            int invocation = ++serial;
            String chosenStatus = selected(status);
            // The admin endpoint distinguishes an explicit empty status (all) from its PENDING default.
            boolean useAdminEndpoint = admin;
            String path = useAdminEndpoint ? "/api/admin/reports?" : "/api/reports?";
            path += "limit=50&offset=" + offset;
            if (mine) path += "&mine=true";
            if (!query.getText().isBlank()) path += "&query=" + encode(query.getText().trim());
            if (category.getSelectedIndex() > 0) path += "&category=" + encode(selected(category));
            if (kind.getSelectedIndex() > 0) path += "&kind=" + encode(selected(kind));
            if (!"All statuses".equals(chosenStatus)) path += "&status=" + encode(chosenStatus);
            else path += "&status=";
            final int pageOffset = offset;
            previous.setEnabled(false); next.setEnabled(false);
            request("GET", path, null, data -> {
                if (serial != invocation) return;
                rows.clear(); model.setRowCount(0);
                for (JsonElement element : array(data, "reports")) {
                    JsonObject report = element.getAsJsonObject(); rows.add(report);
                    model.addRow(new Object[]{number(report, "id"), text(report, "kind"), text(report, "title"), text(report, "category"), text(report, "location"), text(report, "eventDate"), reportStatusLabel(text(report, "status")), text(report, "ownerName")});
                }
                long total = number(data, "total");
                pageInfo.setText(rows.isEmpty() ? "No reports found · " + total + " total" : (pageOffset + 1) + "–" + (pageOffset + rows.size()) + " of " + total);
                previous.setEnabled(pageOffset > 0);
                next.setEnabled(pageOffset + rows.size() < total);
                notice("Reports updated. " + total + " matching report(s).");
            }, search);
        }
    }

    private void loadDetail(long id) {
        int invocation = ++detailVersion;
        request("GET", "/api/reports/" + id, null, data -> {
            if (invocation == detailVersion) showDetail(data.getAsJsonObject("report"));
        });
    }

    private void showDetail(JsonObject report) {
        final long id = number(report, "id");
        final boolean owner = number(report, "ownerId") == number(user, "id");
        JDialog dialog = new JDialog(frame, "Report #" + id, false);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel panel = padded(new BorderLayout(12, 12));
        JTextArea detail = readOnly("REPORT #" + id + "   •   " + text(report, "kind") + "   •   " + reportStatusLabel(text(report, "status")) +
                "\n\n" + text(report, "title") + "\n\nCategory: " + text(report, "category") + "\nLocation: " + text(report, "location") +
                "\nEvent date: " + text(report, "eventDate") + "\nPosted by: " + text(report, "ownerName") +
                "\nCreated: " + text(report, "createdAt") + "\nUpdated: " + text(report, "updatedAt") + "\n\n" + text(report, "description"));
        detail.setCaretPosition(0);
        panel.add(new JScrollPane(detail), BorderLayout.CENTER);
        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        if (owner || isAdmin()) {
            JButton matches = new JButton("Find opposite-kind matches");
            matches.addActionListener(e -> request("GET", "/api/reports/" + id + "/matches", null,
                    data -> showMatches(id, array(data, "reports")), matches));
            actions.add(matches);
            if (canReturn(text(report, "status"), owner, isAdmin(), false)) {
                JButton returned = new JButton("Mark returned / recovered");
                returned.addActionListener(e -> confirmReturn(id, dialog));
                actions.add(returned);
            }
        }
        if (isAdmin() && "PENDING".equals(text(report, "status"))) {
            JButton approve = primary("Publish report");
            JButton reject = new JButton("Reject report");
            approve.addActionListener(e -> moderate(id, "OPEN", dialog));
            reject.addActionListener(e -> moderate(id, "REJECTED", dialog));
            actions.add(approve); actions.add(reject);
        }
        bottom.add(actions);
        if (!owner && "OPEN".equals(text(report, "status"))) {
            JPanel claim = new JPanel(new GridBagLayout());
            claim.setBorder(BorderFactory.createTitledBorder("Private claim — share proof that only the owner would know"));
            JTextArea evidence = inputArea(3);
            JTextArea message = inputArea(2);
            int row = addRow(claim, 0, "Evidence", new JScrollPane(evidence));
            row = addRow(claim, row, "Message", new JScrollPane(message));
            JButton send = primary("Submit private claim");
            addRow(claim, row, "", send);
            send.addActionListener(e -> {
                if (evidence.getText().isBlank()) { problem("Add identifying evidence before submitting a claim."); return; }
                if (!confirm("Submit this private claim to the report owner and administrators?", dialog)) return;
                JsonObject body = new JsonObject();
                body.addProperty("evidence", evidence.getText().trim());
                body.addProperty("message", message.getText().trim());
                requestWithConflict("POST", "/api/reports/" + id + "/claims", body, data -> {
                    invalidateDetailsAndRefresh(); notice("Private claim submitted. Status: " + claimStatusLabel(text(data.getAsJsonObject("claim"), "status")) + ".");
                }, this::invalidateDetailsAndRefresh, dialogButtons(dialog.getContentPane()));
            });
            bottom.add(claim);
        }
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel closeRow = new JPanel(new FlowLayout(FlowLayout.RIGHT)); closeRow.add(close); bottom.add(closeRow);
        panel.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.setSize(760, 760);
        dialog.setLocationRelativeTo(frame);
        dialog.setVisible(true);
    }

    private void moderate(long id, String status, JDialog dialog) {
        if (!confirm(("OPEN".equals(status) ? "Publish" : "Reject") + " report #" + id + "?", dialog)) return;
        mutate(dialog, "/api/admin/reports/" + id, statusBody(status), "Report moderation saved: " + reportStatusLabel(status) + ".");
    }

    private void showMatches(long source, JsonArray matches) {
        JDialog dialog = new JDialog(frame, "Match suggestions for report #" + source, false);
        JPanel panel = padded(new BorderLayout(12, 12));
        panel.add(readOnly("Opposite-kind OPEN reports ranked by deterministic similarity. Scores are not proof of ownership. Verify details privately before handing over an item."), BorderLayout.NORTH);
        DefaultTableModel model = model("ID", "Score", "Type", "Title", "Category", "Location", "Event date");
        JTable table = table(model);
        List<JsonObject> rows = new ArrayList<>();
        for (JsonElement element : matches) {
            JsonObject report = element.getAsJsonObject(); rows.add(report);
            model.addRow(new Object[]{number(report, "id"), report.has("score") ? report.get("score").getAsDouble() : 0d, text(report, "kind"), text(report, "title"), text(report, "category"), text(report, "location"), text(report, "eventDate")});
        }
        panel.add(new JScrollPane(table), BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(new JLabel(rows.isEmpty() ? "No match suggestions right now." : rows.size() + " suggestion(s)"), BorderLayout.WEST);
        JButton open = primary("Open selected report");
        open.addActionListener(e -> { JsonObject row = selectedRow(table, rows); if (row != null) loadDetail(number(row, "id")); });
        footer.add(open, BorderLayout.EAST); panel.add(footer, BorderLayout.SOUTH);
        dialog.setContentPane(panel); dialog.setSize(900, 520); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
    }

    private final class ClaimsPanel extends JPanel implements Refreshable {
        private final DefaultTableModel model = model("ID", "Report", "Claimant", "Relation", "Claim status", "Report status", "Created");
        private final JTable table = table(model);
        private final List<JsonObject> rows = new ArrayList<>();
        private final JLabel summary = new JLabel("Refresh to load your private claims.");
        private final JButton refresh = new JButton("Refresh claims");
        private int serial;
        ClaimsPanel() {
            super(new BorderLayout(10, 10)); setBorder(new EmptyBorder(16, 16, 16, 16));
            JTextField search = field("", "Search the loaded claims");
            JComboBox<String> relation = new JComboBox<>(isAdmin() ? new String[]{"All visible claims", "On my reports", "My submissions"} : new String[]{"All my claims", "On my reports", "My submissions"});
            JComboBox<String> state = new JComboBox<>(new String[]{"All statuses", "PENDING", "APPROVED", "REJECTED"});
            state.setRenderer(statusRenderer(true));
            JPanel top = new JPanel(new BorderLayout(8, 8));
            top.add(search, BorderLayout.CENTER);
            JPanel options = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); options.add(relation); options.add(state); options.add(refresh); top.add(options, BorderLayout.EAST);
            top.add(new JLabel("Evidence is private. Open a claim to read it; report owners and admins can decide pending claims."), BorderLayout.SOUTH);
            add(top, BorderLayout.NORTH); add(new JScrollPane(table), BorderLayout.CENTER);
            Runnable filter = () -> filterRows(table, search.getText(), row -> {
                int modelRow = row.getIdentifier();
                if (modelRow < 0 || modelRow >= rows.size()) return false;
                JsonObject item = rows.get(modelRow);
                boolean related = relation.getSelectedIndex() == 0 || (relation.getSelectedIndex() == 1 ? number(item, "reportOwnerId") == number(user, "id") : number(item, "claimantId") == number(user, "id"));
                return related && (claimMatchesStatus(item, selected(state)));
            });
            onChange(search, filter); relation.addActionListener(e -> filter.run()); state.addActionListener(e -> filter.run());
            JButton open = primary("Open selected claim");
            open.addActionListener(e -> { JsonObject row = selectedRow(table, rows); if (row != null) showClaim(row); });
            JPanel footer = new JPanel(new BorderLayout()); footer.add(summary, BorderLayout.WEST); footer.add(open, BorderLayout.EAST); add(footer, BorderLayout.SOUTH);
            refresh.addActionListener(e -> refresh());
            table.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2) { JsonObject row = selectedRow(table, rows); if (row != null) showClaim(row); } }
            });
        }
        @Override public void refresh() {
            int invocation = ++serial;
            request("GET", "/api/claims", null, data -> {
                if (serial != invocation) return;
                // Clear the old filter while replacing its underlying row list.
                @SuppressWarnings("unchecked") TableRowSorter<DefaultTableModel> sorter = (TableRowSorter<DefaultTableModel>) table.getRowSorter();
                RowFilter<? super DefaultTableModel, ? super Integer> old = sorter.getRowFilter();
                sorter.setRowFilter(null);
                model.setRowCount(0); rows.clear();
                for (JsonElement element : array(data, "claims")) {
                    JsonObject claim = element.getAsJsonObject(); rows.add(claim);
                    String relation = number(claim, "reportOwnerId") == number(user, "id") ? "On my report" : number(claim, "claimantId") == number(user, "id") ? "My submission" : "Admin review";
                    model.addRow(new Object[]{number(claim, "id"), text(claim, "reportTitle"), text(claim, "claimantName"), relation, claimStatusLabel(text(claim, "status")), reportStatusLabel(text(claim, "reportStatus")), text(claim, "createdAt")});
                }
                sorter.setRowFilter(old);
                summary.setText(rows.isEmpty() ? "No visible claims yet." : rows.size() + " visible private claim(s) · filters apply locally");
                notice("Private claims updated.");
            }, refresh);
        }
    }

    private void showClaim(JsonObject claim) {
        long id = number(claim, "id");
        JDialog dialog = new JDialog(frame, "Private claim #" + id, false);
        JPanel panel = padded(new BorderLayout(12, 12));
        JTextArea details = readOnly("CLAIM #" + id + "   •   " + claimStatusLabel(text(claim, "status")) + "\n\nReport: " + text(claim, "reportTitle") + " (#" + text(claim, "reportId") + ")\nReport status: " + reportStatusLabel(text(claim, "reportStatus")) + "\nClaimant: " + text(claim, "claimantName") + "\nSubmitted: " + text(claim, "createdAt") + "\n\nPRIVATE EVIDENCE\n" + text(claim, "evidence") + "\n\nMESSAGE\n" + text(claim, "message"));
        panel.add(new JScrollPane(details), BorderLayout.CENTER);
        JPanel actions = new JPanel(new GridLayout(0, 2, 8, 8));
        JButton report = new JButton("Open report");
        report.addActionListener(e -> loadDetail(number(claim, "reportId"))); actions.add(report);
        boolean canDecide = canDecideClaim(claim, number(user, "id"), isAdmin());
        if (canDecide) {
            JButton approve = primary("Approve claim"); JButton reject = new JButton("Reject claim");
            approve.addActionListener(e -> decideClaim(id, "APPROVED", dialog));
            reject.addActionListener(e -> decideClaim(id, "REJECTED", dialog)); actions.add(approve); actions.add(reject);
        }
        if (canReturn(text(claim, "reportStatus"), number(claim, "reportOwnerId") == number(user, "id"),
                isAdmin(), number(claim, "claimantId") == number(user, "id") && "APPROVED".equals(text(claim, "status")))) {
            JButton returned = new JButton("Mark returned / recovered");
            returned.addActionListener(e -> confirmReturn(number(claim, "reportId"), dialog));
            actions.add(returned);
        }
        JButton close = new JButton("Close"); close.addActionListener(e -> dialog.dispose()); actions.add(close);
        panel.add(actions, BorderLayout.SOUTH); dialog.setContentPane(panel); dialog.setSize(720, 560); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
    }

    private void decideClaim(long id, String decision, JDialog dialog) {
        String message = "APPROVED".equals(decision) ? "Approve claim #" + id + "? This approves ownership, marks the report Claimed — awaiting handover, and rejects other pending claims. It does not confirm return." : "Reject claim #" + id + "?";
        if (!confirm(message, dialog)) return;
        mutate(dialog, "/api/claims/" + id, statusBody(decision), "Claim decision saved.");
    }

    private final class UsersPanel extends JPanel implements Refreshable {
        private final DefaultTableModel model = model("ID", "Name", "Email", "Role", "Disabled");
        private final JTable table = table(model);
        private final List<JsonObject> rows = new ArrayList<>();
        private final JButton refresh = new JButton("Refresh users");
        private final JLabel summary = new JLabel("Administrator access only.");
        UsersPanel() {
            super(new BorderLayout(10, 10)); setBorder(new EmptyBorder(16, 16, 16, 16));
            JTextField search = field("", "Search the loaded users");
            JPanel top = new JPanel(new BorderLayout(8, 8)); top.add(search, BorderLayout.CENTER); top.add(refresh, BorderLayout.EAST);
            add(top, BorderLayout.NORTH); add(new JScrollPane(table), BorderLayout.CENTER);
            onChange(search, () -> filterRows(table, search.getText(), null));
            JButton toggle = new JButton("Enable / disable selected user");
            toggle.addActionListener(e -> {
                JsonObject selected = selectedRow(table, rows); if (selected == null) return;
                long id = number(selected, "id");
                if (id == number(user, "id")) { problem("You cannot disable your own administrator account."); return; }
                boolean disable = !bool(selected, "disabled");
                if (!confirm((disable ? "Disable" : "Enable") + " account " + text(selected, "email") + "?" + (disable ? " Active sessions will be revoked by the server." : ""), frame)) return;
                JsonObject body = new JsonObject(); body.addProperty("disabled", disable);
                request("PATCH", "/api/admin/users/" + id, body, data -> { refresh(); notice("Account status saved."); }, toggle);
            });
            JPanel footer = new JPanel(new BorderLayout()); footer.add(summary, BorderLayout.WEST); footer.add(toggle, BorderLayout.EAST); add(footer, BorderLayout.SOUTH);
            refresh.addActionListener(e -> refresh());
        }
        @Override public void refresh() {
            request("GET", "/api/admin/users", null, data -> {
                model.setRowCount(0); rows.clear();
                for (JsonElement element : array(data, "users")) {
                    JsonObject item = element.getAsJsonObject(); rows.add(item);
                    model.addRow(new Object[]{number(item, "id"), text(item, "name"), text(item, "email"), text(item, "role"), bool(item, "disabled")});
                }
                summary.setText(rows.isEmpty() ? "No accounts returned." : rows.size() + " account(s) · search applies locally");
                notice("User accounts updated.");
            }, refresh);
        }
    }

    private final class AuditPanel extends JPanel implements Refreshable {
        private final DefaultTableModel model = model("ID", "Actor ID", "Action", "Target ID", "Created");
        private final JTable table = table(model);
        private final JButton refresh = new JButton("Refresh audit");
        private final JLabel summary = new JLabel("Server-recorded administrative actions.");
        AuditPanel() {
            super(new BorderLayout(10, 10)); setBorder(new EmptyBorder(16, 16, 16, 16));
            JTextField search = field("", "Search the loaded audit events");
            JPanel top = new JPanel(new BorderLayout(8, 8)); top.add(search, BorderLayout.CENTER); top.add(refresh, BorderLayout.EAST);
            add(top, BorderLayout.NORTH); add(new JScrollPane(table), BorderLayout.CENTER); add(summary, BorderLayout.SOUTH);
            onChange(search, () -> filterRows(table, search.getText(), null)); refresh.addActionListener(e -> refresh());
        }
        @Override public void refresh() {
            request("GET", "/api/admin/audit", null, data -> {
                model.setRowCount(0);
                for (JsonElement element : array(data, "events")) {
                    JsonObject event = element.getAsJsonObject(); model.addRow(new Object[]{number(event, "id"), text(event, "actorId"), text(event, "action"), text(event, "targetId"), text(event, "createdAt")});
                }
                summary.setText(model.getRowCount() == 0 ? "No audit events returned." : model.getRowCount() + " audit event(s) returned by the server"); notice("Audit log updated.");
            }, refresh);
        }
    }

    private void refreshLists() {
        refreshStats();
        if (browse != null) browse.refresh();
        if (own != null) own.refresh();
        if (moderation != null) moderation.refresh();
        if (claims != null) claims.refresh();
        if (audit != null) audit.refresh();
    }

    private void confirmReturn(long reportId, JDialog dialog) {
        if (!confirm("Confirm report #" + reportId + " only if the item has actually been handed over or recovered. " +
                "Ownership approval alone is not a return. This cannot be reopened and any pending claims will be rejected. Mark returned / recovered?", dialog)) return;
        mutate(dialog, "/api/reports/" + reportId, statusBody("RETURNED"), "Item marked returned / recovered.");
    }

    private void mutate(JDialog dialog, String path, JsonObject body, String message) {
        Runnable reload = this::invalidateDetailsAndRefresh;
        requestWithConflict("PATCH", path, body, data -> { reload.run(); notice(message); }, reload,
                dialogButtons(dialog.getContentPane()));
    }

    private void invalidateDetailsAndRefresh() {
        detailVersion++;
        // Other open cards may describe the same report or a competing claim: invalidate all snapshots.
        for (Window window : frame.getOwnedWindows()) window.dispose();
        refreshLists();
    }

    private static JButton[] dialogButtons(Container container) {
        List<JButton> buttons = new ArrayList<>();
        for (Component component : container.getComponents()) {
            if (component instanceof JButton button) buttons.add(button);
            else if (component instanceof Container child) buttons.addAll(Arrays.asList(dialogButtons(child)));
        }
        return buttons.toArray(JButton[]::new);
    }

    private void logout() {
        // Capture the current endpoint/token, then immediately remove the local session and dialogs.
        final String oldToken = token;
        final String oldServer = serverUrl;
        clearSession("Signed out locally. Revoking server session…");
        activeRequests++; updateBusy();
        new SwingWorker<JsonObject, Void>() {
            @Override protected JsonObject doInBackground() throws Exception { return exchange(client, oldServer, oldToken, "POST", "/api/auth/logout", null); }
            @Override protected void done() {
                activeRequests--; updateBusy();
                try { get(); if (token == null) notice("Signed out. Server session revoked."); }
                catch (Exception ex) { if (token == null) notice("Signed out locally. Server revocation could not be confirmed; the server session will expire."); }
            }
        }.execute();
    }

    private void clearSession(String message) {
        sessionVersion++;
        token = null; user = null;
        for (Window window : frame.getOwnedWindows()) window.dispose();
        browse = null; own = null; claims = null; moderation = null; users = null; audit = null; tabs = null;
        showAuthentication(); notice(message);
    }

    /** Starts every network operation on a SwingWorker, with all UI updates confined to done(). */
    private void request(String method, String path, JsonObject body, Consumer<JsonObject> success, JButton... buttons) {
        requestWithConflict(method, path, body, success, null, buttons);
    }

    private void requestWithConflict(String method, String path, JsonObject body, Consumer<JsonObject> success,
                                     Runnable conflict, JButton... buttons) {
        final String endpoint = serverUrl;
        final String sessionToken = token;
        final int version = sessionVersion;
        final String payload = body == null ? null : GSON.toJson(body);
        for (JButton button : buttons) button.setEnabled(false);
        activeRequests++; updateBusy(); notice("Contacting campus server…");
        new SwingWorker<JsonObject, Void>() {
            @Override protected JsonObject doInBackground() throws Exception { return exchange(client, endpoint, sessionToken, method, path, payload); }
            @Override protected void done() {
                activeRequests--; updateBusy();
                for (JButton button : buttons) button.setEnabled(true);
                if (version != sessionVersion || !frame.isDisplayable()) return;
                try { success.accept(get()); }
                catch (CancellationException ignored) { notice("Request cancelled."); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); problem("The request was interrupted."); }
                catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    if (cause instanceof ApiException api && api.status == 401 && sessionToken != null) {
                        clearSession("Your session expired or was revoked. Sign in again.");
                    } else {
                        if (cause instanceof ApiException api && api.status == 409 && conflict != null) conflict.run();
                        problem(errorMessage(cause));
                    }
                } catch (RuntimeException ex) {
                    problem("The server returned an unexpected response. Refresh and try again.");
                }
            }
        }.execute();
    }

    /** Called only from doInBackground. Redirects are disabled to avoid forwarding credentials. */
    private static JsonObject exchange(HttpClient client, String endpoint, String sessionToken, String method, String path, String payload) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint + path))
                .timeout(Duration.ofSeconds(30)).header("Accept", "application/json");
        if (sessionToken != null) builder.header("Authorization", "Bearer " + sessionToken);
        if (payload != null) builder.header("Content-Type", "application/json; charset=utf-8");
        builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonObject data = null;
        try {
            JsonElement parsed = JsonParser.parseString(response.body());
            if (parsed.isJsonObject()) data = parsed.getAsJsonObject();
        } catch (RuntimeException ignored) { /* Preserve HTTP error status, without exposing raw HTML responses. */ }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String message = data == null ? "Server returned HTTP " + response.statusCode() + ". Check the server address and availability." : text(data, "error");
            if (message.isBlank()) message = "Request failed (HTTP " + response.statusCode() + ").";
            throw new ApiException(response.statusCode(), message);
        }
        if (data == null) throw new ApiException(response.statusCode(), "The server did not return a JSON object. Check the server URL.");
        return data;
    }

    private static final class ApiException extends Exception {
        final int status;
        ApiException(int status, String message) { super(message); this.status = status; }
    }
    private static String errorMessage(Throwable cause) {
        if (cause instanceof ApiException) return cause.getMessage();
        if (cause instanceof java.net.http.HttpTimeoutException) return "The server timed out. Check connectivity and try again. A timed-out write may have reached the server; refresh before retrying.";
        if (cause instanceof java.net.ConnectException) return "Cannot connect to the campus server. Verify its address and that the server is running.";
        if (cause instanceof javax.net.ssl.SSLException) return "The HTTPS connection could not be verified. Check the server certificate; certificate verification is not bypassed.";
        return "Network request failed. Check the server URL and connection. If this was a write, refresh before retrying because it may have reached the server.";
    }
    private void updateBusy() { progress.setVisible(activeRequests > 0); }
    private void notice(String message) { feedback.setText(" " + message); feedback.setToolTipText(message); }
    private void problem(String message) {
        notice(message);
        // A text area prevents Swing HTML interpretation of server-supplied error strings.
        JTextArea text = readOnly(message); text.setColumns(55); text.setRows(Math.min(8, 2 + message.length() / 55));
        JOptionPane.showMessageDialog(frame, new JScrollPane(text), "Please check", JOptionPane.WARNING_MESSAGE);
    }
    private boolean isAdmin() { return user != null && "ADMIN".equals(text(user, "role")); }
    private void redraw() { root.revalidate(); root.repaint(); }
    private static boolean confirm(String message, Component parent) {
        JTextArea text = readOnly(message); text.setColumns(48);
        return JOptionPane.showConfirmDialog(parent, text, "Confirm action", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.OK_OPTION;
    }
    static String reportStatusLabel(String status) {
        return switch (status) {
            case "PENDING" -> "Pending review";
            case "OPEN" -> "Open";
            case "CLAIMED" -> "Claimed — awaiting handover";
            case "RETURNED" -> "Returned / recovered";
            case "RESOLVED" -> "Resolved — legacy record (handover not confirmed)";
            case "REJECTED" -> "Rejected";
            case "" -> "Unknown (refresh required)";
            default -> status;
        };
    }
    static String claimStatusLabel(String status) {
        return switch (status) {
            case "PENDING" -> "Awaiting decision";
            case "APPROVED" -> "Ownership approved / claimed";
            case "REJECTED" -> "Rejected";
            default -> status;
        };
    }
    static String[] reportStatusOptions(boolean privateStatuses) {
        return privateStatuses ? new String[]{"All statuses", "PENDING", "OPEN", "CLAIMED", "RETURNED", "RESOLVED", "REJECTED"}
                : new String[]{"OPEN", "CLAIMED", "RETURNED", "RESOLVED"};
    }
    private static ListCellRenderer<? super String> statusRenderer(boolean claim) {
        return new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                label.putClientProperty("html.disable", Boolean.TRUE);
                label.setText(claim ? claimStatusLabel(String.valueOf(value)) : reportStatusLabel(String.valueOf(value)));
                return label;
            }
        };
    }
    static boolean canReturn(String reportStatus, boolean owner, boolean admin, boolean approvedClaimant) {
        return (owner || admin) && ("PENDING".equals(reportStatus) || "OPEN".equals(reportStatus) || "CLAIMED".equals(reportStatus))
                || approvedClaimant && "CLAIMED".equals(reportStatus);
    }
    static boolean canDecideClaim(JsonObject claim, long actorId, boolean admin) {
        return (admin || number(claim, "reportOwnerId") == actorId) && number(claim, "claimantId") != actorId
                && "PENDING".equals(text(claim, "status")) && "OPEN".equals(text(claim, "reportStatus"));
    }
    static boolean claimMatchesStatus(JsonObject claim, String status) {
        return "All statuses".equals(status) || status.equals(text(claim, "status"));
    }
    private static JsonObject statusBody(String status) { JsonObject body = new JsonObject(); body.addProperty("status", status); return body; }
    private static String selected(JComboBox<String> combo) { return String.valueOf(combo.getSelectedItem()); }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String text(JsonObject object, String key) {
        return object == null || !object.has(key) || object.get(key).isJsonNull() ? "" : object.get(key).getAsString();
    }
    private static long number(JsonObject object, String key) {
        return object == null || !object.has(key) || object.get(key).isJsonNull() ? 0L : object.get(key).getAsLong();
    }
    private static boolean bool(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull() && object.get(key).getAsBoolean();
    }
    private static JsonArray array(JsonObject object, String key) {
        if (!object.has(key) || !object.get(key).isJsonArray()) throw new IllegalArgumentException("Missing array: " + key);
        return object.getAsJsonArray(key);
    }
    private static String[] prepend(String first, String[] remaining) {
        String[] options = new String[remaining.length + 1]; options[0] = first; System.arraycopy(remaining, 0, options, 1, remaining.length); return options;
    }
    private static JPanel padded(LayoutManager layout) {
        JPanel panel = new JPanel(layout); panel.setBorder(new EmptyBorder(22, 24, 22, 24)); return panel;
    }
    private static JTextField field(String value, String description) {
        JTextField field = new JTextField(value, 26); field.setToolTipText(description); field.getAccessibleContext().setAccessibleName(description); return field;
    }
    private static JTextArea inputArea(int rows) {
        JTextArea area = new JTextArea(rows, 36); area.setLineWrap(true); area.setWrapStyleWord(true); area.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13)); return area;
    }
    private static JTextArea readOnly(String value) {
        JTextArea area = inputArea(0); area.setText(value); area.setEditable(false); area.setOpaque(false); area.setForeground(NAVY); return area;
    }
    private static JButton primary(String title) {
        JButton button = new JButton(title); button.setForeground(TEAL); button.setFont(button.getFont().deriveFont(Font.BOLD)); return button;
    }
    private static int addRow(JPanel form, int row, String label, Component component) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.gridy = row; c.anchor = GridBagConstraints.NORTHWEST; c.insets = new Insets(8, 8, 8, 16); c.fill = GridBagConstraints.HORIZONTAL;
        JLabel caption = new JLabel(label); caption.setLabelFor(component); form.add(caption, c);
        c.gridx = 1; c.weightx = 1; c.insets = new Insets(6, 0, 6, 8); form.add(component, c);
        return row + 1;
    }
    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
            @Override public Class<?> getColumnClass(int column) {
                return getRowCount() == 0 || getValueAt(0, column) == null ? Object.class : getValueAt(0, column).getClass();
            }
        };
    }
    private static JTable table(DefaultTableModel model) {
        JTable table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true); table.setFillsViewportHeight(true); table.setRowHeight(31);
        table.setShowVerticalLines(false); table.setIntercellSpacing(new Dimension(0, 1));
        table.getTableHeader().setReorderingAllowed(false);
        DefaultTableCellRenderer safe = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int row, int column) {
                JLabel label = (JLabel) super.getTableCellRendererComponent(t, value, selected, focus, row, column);
                label.putClientProperty("html.disable", Boolean.TRUE);
                label.setText(value == null ? "" : String.valueOf(value));
                label.setToolTipText(null);
                if (!selected) label.setBackground(row % 2 == 0 ? Color.WHITE : new Color(246, 249, 252));
                label.setBorder(new EmptyBorder(5, 8, 5, 8));
                return label;
            }
        };
        table.setDefaultRenderer(Object.class, safe); table.setDefaultRenderer(Number.class, safe);
        table.setDefaultRenderer(Long.class, safe); table.setDefaultRenderer(Double.class, safe);
        return table;
    }
    private JsonObject selectedRow(JTable table, List<JsonObject> rows) {
        int index = table.getSelectedRow();
        if (index < 0) { problem("Select a row first."); return null; }
        int modelIndex = table.convertRowIndexToModel(index);
        if (modelIndex < 0 || modelIndex >= rows.size()) { problem("The list changed. Select the row again."); return null; }
        return rows.get(modelIndex);
    }
    private static void onChange(JTextField field, Runnable action) {
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
        });
    }
    private static void filterRows(JTable table, String query, java.util.function.Predicate<RowFilter.Entry<? extends DefaultTableModel, ? extends Integer>> extra) {
        @SuppressWarnings("unchecked") TableRowSorter<DefaultTableModel> sorter = (TableRowSorter<DefaultTableModel>) table.getRowSorter();
        String needle = query.trim().toLowerCase(java.util.Locale.ROOT);
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> row) {
                if (extra != null && !extra.test(row)) return false;
                if (needle.isEmpty()) return true;
                for (int i = 0; i < row.getValueCount(); i++) if (row.getStringValue(i).toLowerCase(java.util.Locale.ROOT).contains(needle)) return true;
                return false;
            }
        });
    }
}
