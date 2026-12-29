package link.own;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.text.format.DateFormat;
import android.telecom.TelecomManager;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ViewFlipper;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class MainActivity extends AppCompatActivity {
    private static final int PICK_FILE = 1;
    private static final int SAVE_FILE = 2;
    private static final int SCAN_QR = 3;
    private static final int ALLOW_ALERTS = 4;
    private static final int ALLOW_DIRECTORY = 5;
    private static final int ALLOW_CALL = 6;
    private static final int ENABLE_MIRROR = 1;
    private static final int ENABLE_REPLIES = 2;
    private static final String PERMISSION_ASKED = "permission_asked:";
    private static final String DIRECTORY_PERMISSION_ASKED = "directory_permission_asked:";
    private static final String[] DIRECTORY_PERMISSIONS = {
        Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG
    };
    private static final int[] TABS = {R.id.tab_status, R.id.tab_alerts, R.id.tab_files, R.id.tab_calls};
    private int ink;
    private int muted;
    private static final int FILES_TAB = 2;
    private static final long STATUS_INTERVAL_MS = 7000;

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService statusWorker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable heartbeat = () -> checkConnection(false);
    private EditText server;
    private EditText key;
    private Button connect;
    private Button scan;
    private Button nearby;
    private Button shareDirectory;
    private TextView directoryState;
    private boolean directoryImported;
    private Button notificationAccess;
    private Button fileAlerts;
    private Button testAlert;
    private Button pick;
    private Button sendShared;
    private Button refresh;
    private MaterialSwitch mirror;
    private MaterialSwitch backgroundReplies;
    private boolean updatingAlertControls;
    private int pendingAlertSetup;
    private Chip networkState;
    private TextView networkTitle;
    private TextView networkDetails;
    private TextView bluetoothState;
    private TextView callsBluetooth;
    private Button checkNow;
    private ViewFlipper pages;
    private BottomNavigationView navigation;
    private LiquidGlassDock glassDock;
    private LinearProgressIndicator connectionProgress;
    private OwnLinkToast toast;
    private boolean visible;
    private boolean checking;
    private boolean online;
    private Connection checkedConnection;
    private long lastVerified;
    private int activeTab;
    private TextView accessState;
    private LinearLayout files;
    private Uri sharedUri;
    private String downloadId;
    private String downloadName;
    private long downloadSize;
    private boolean busy;
    private NearbyDiscovery discovery;
    private String nearbyHost;
    private String selectedHost;
    private String pendingNumber;
    private long nearbySeen;
    private final Set<String> seenFiles = new HashSet<>();
    private final Runnable expireNearby = () -> {
        if (nearbyHost != null && SystemClock.elapsedRealtime() - nearbySeen >= 5500) {
            nearbyHost = null;
            nearby.setVisibility(View.GONE);
        }
    };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        ink = getColor(R.color.own_ink);
        muted = getColor(R.color.own_muted);
        makeScreen();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (activeTab != 0) {
                    showTab(0);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    setEnabled(true);
                }
            }
        });
        Connection saved = Connection.saved(this);
        if (saved != null) {
            if (saved.pin.isEmpty()) {
                server.setText(saved.server);
                key.setText(saved.key);
            }
            updateNetwork(saved, null, false);
        }
        mirror.setOnCheckedChangeListener((view, on) -> {
            if (updatingAlertControls) return;
            if (on) enableAlerts(ENABLE_MIRROR);
            else {
                ReplySession.pause(this);
                updateAlertControls();
                message("Notification sync paused.", false);
            }
        });
        backgroundReplies.setOnCheckedChangeListener((view, on) -> {
            if (updatingAlertControls) return;
            if (on) enableAlerts(ENABLE_REPLIES);
            else {
                ReplySession.disableReplies(this);
                updateAlertControls();
                message("Replies paused. Notifications still sync.", false);
            }
        });

        if (state != null) {
            sharedUri = state.getParcelable("sharedUri");
            downloadId = state.getString("downloadId");
            downloadName = state.getString("downloadName");
            downloadSize = state.getLong("downloadSize");
            selectedHost = state.getString("selectedHost");
            pendingNumber = state.getString("pendingNumber");
            pendingAlertSetup = state.getInt("pendingAlertSetup");
            showTab(state.getInt("activeTab"));
        } else {
            handleShare(getIntent());
        }
        updateControls();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        checkConnection(false);
        try {
            discovery = new NearbyDiscovery((name, host) -> runOnUiThread(() -> {
                if (isDestroyed() || discovery == null) return;
                nearbyHost = host;
                nearbySeen = SystemClock.elapsedRealtime();
                nearby.setText("Pair with " + name);
                nearby.setVisibility(View.VISIBLE);
                nearby.removeCallbacks(expireNearby);
                nearby.postDelayed(expireNearby, 5700);
            }));
        } catch (IOException unavailable) {
            // A QR code still connects directly if discovery is unavailable.
        }
    }

    @Override
    protected void onStop() {
        visible = false;
        main.removeCallbacks(heartbeat);
        toast.close();
        if (discovery != null) discovery.close();
        discovery = null;
        nearby.removeCallbacks(expireNearby);
        nearbyHost = null;
        nearby.setVisibility(View.GONE);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (PhoneData.granted(this, Manifest.permission.CALL_PHONE)) rememberPermission(Manifest.permission.CALL_PHONE);
        if (Build.VERSION.SDK_INT >= 33 && PhoneData.granted(this, Manifest.permission.POST_NOTIFICATIONS)) {
            rememberPermission(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (accessState != null) updateControls();
        int setup = pendingAlertSetup;
        pendingAlertSetup = 0;
        if (setup != 0 && ReplySession.notificationAccess(this)) {
            enableAlerts(setup);
        } else {
            resumeBackgroundSync();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShare(intent);
        updateControls();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("sharedUri", sharedUri);
        state.putString("downloadId", downloadId);
        state.putString("downloadName", downloadName);
        state.putLong("downloadSize", downloadSize);
        state.putString("selectedHost", selectedHost);
        state.putString("pendingNumber", pendingNumber);
        state.putInt("pendingAlertSetup", pendingAlertSetup);
        state.putInt("activeTab", activeTab);
    }

    @Override
    protected void onDestroy() {
        work.shutdown();
        statusWorker.shutdownNow();
        super.onDestroy();
    }

    private void makeScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.own_canvas));
        LinearLayout screen = column();
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle("OwnLink");
        toolbar.setTitleTextColor(ink);
        toolbar.setLogo(R.drawable.ownlink);
        toolbar.setContentInsetsRelative(dp(16), dp(16));
        toolbar.setMinimumHeight(dp(62));
        screen.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        pages = new ViewFlipper(this);
        screen.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout statusPage = page();
        LinearLayout alertsPage = page();
        LinearLayout filesPage = page();
        LinearLayout callsPage = page();

        MaterialCardView heroCard = new MaterialCardView(this);
        heroCard.setRadius(dp(27));
        heroCard.setCardElevation(0);
        heroCard.setCardBackgroundColor(OwnLinkStyle.NIGHT);
        heroCard.setClipToOutline(true);
        LinearLayout hero = column();
        GradientDrawable connectionFill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff142540, 0xff263f68});
        hero.setBackground(connectionFill);
        hero.setPadding(dp(20), dp(17), dp(20), dp(14));
        heroCard.addView(hero, new FrameLayout.LayoutParams(-1, -2));
        statusPage.addView(heroCard);
        networkState = new Chip(this);
        networkState.setText("Ready to pair");
        networkState.setTextColor(0xffdeebff);
        networkState.setChipIconResource(R.drawable.ic_offline);
        networkState.setChipIconTint(ColorStateList.valueOf(0xffb4ccfa));
        networkState.setChipBackgroundColor(ColorStateList.valueOf(0xff334a70));
        networkState.setChipStrokeWidth(0);
        networkState.setCheckable(false);
        networkState.setClickable(false);
        networkState.setFocusable(false);
        hero.addView(networkState, new LinearLayout.LayoutParams(-2, -2));
        networkTitle = text("Device status", 29, OwnLinkStyle.WHITE);
        networkTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        networkTitle.setPadding(0, dp(5), 0, dp(5));
        networkTitle.setAccessibilityHeading(true);
        hero.addView(networkTitle);
        networkDetails = text("Connect your phone and Fedora to the same Wi-Fi or hotspot.", 15, 0xffd7e5ff);
        hero.addView(networkDetails);
        MaterialButton check = button("Check connection", true, R.drawable.ic_refresh);
        check.setBackgroundTintList(ColorStateList.valueOf(0xffdbe6ff));
        check.setTextColor(0xff16315f);
        check.setIconTint(ColorStateList.valueOf(0xff16315f));
        check.setOnClickListener(view -> checkConnection(true));
        checkNow = check;
        LinearLayout.LayoutParams checkLayout = new LinearLayout.LayoutParams(-2, -2);
        checkLayout.topMargin = dp(8);
        hero.addView(checkNow, checkLayout);
        connectionProgress = new LinearProgressIndicator(this);
        connectionProgress.setIndeterminate(true);
        connectionProgress.setIndicatorColor(OwnLinkStyle.MINT);
        connectionProgress.setTrackColor(0xff405a82);
        connectionProgress.setTrackThickness(dp(2));
        connectionProgress.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams progressLayout = new LinearLayout.LayoutParams(-1, -2);
        progressLayout.topMargin = dp(5);
        hero.addView(connectionProgress, progressLayout);

        LinearLayout pairing = section(statusPage, "Pair with Fedora");
        pairing.addView(text("On Fedora, open Pair phone to display a QR code.", 15, muted));
        nearby = button("Pair with nearby Fedora", true, R.drawable.ic_network);
        nearby.setVisibility(View.GONE);
        nearby.setOnClickListener(view -> openScanner(nearbyHost));
        pairing.addView(nearby);
        scan = button("Scan QR", true, R.drawable.ic_scan);
        scan.setOnClickListener(view -> openScanner(null));
        pairing.addView(scan);
        Button internet = button("Internet setup", false, R.drawable.ic_link);
        pairing.addView(internet);
        LinearLayout advanced = column();
        advanced.setVisibility(View.GONE);
        pairing.addView(advanced);
        internet.setOnClickListener(view -> {
            boolean opening = advanced.getVisibility() != View.VISIBLE;
            if (OwnLinkMotion.enabled()) {
                TransitionManager.beginDelayedTransition(pairing, new AutoTransition().setDuration(150));
            }
            advanced.setVisibility(opening ? View.VISIBLE : View.GONE);
            internet.setText(opening ? "Hide internet setup" : "Internet setup");
        });
        server = field(advanced, "Tailscale HTTPS address", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        key = field(advanced, "Pairing key", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        server.setSaveEnabled(false);
        key.setSaveEnabled(false);
        connect = button("Connect", true, R.drawable.ic_link);
        advanced.addView(connect);
        connect.setOnClickListener(view -> connect());

        LinearLayout bluetoothCard = section(statusPage, "Bluetooth calling");
        bluetoothState = text("Pair the Redmi in Fedora Bluetooth settings to answer calls on your PC.", 15, muted);
        bluetoothCard.addView(bluetoothState);
        Button settings = button("Bluetooth settings", false, R.drawable.ic_bluetooth);
        bluetoothCard.addView(settings);
        settings.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));

        LinearLayout notifications = section(alertsPage, "Phone notifications");
        accessState = text("", 15, muted);
        notifications.addView(accessState);
        notificationAccess = button("Allow notification access", false, R.drawable.ic_settings);
        notifications.addView(notificationAccess);
        notificationAccess.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        mirror = new MaterialSwitch(this);
        mirror.setText("Mirror notifications to Fedora");
        mirror.setTextColor(ink);
        mirror.setTextSize(16);
        mirror.setMinHeight(dp(48));
        notifications.addView(mirror);
        backgroundReplies = new MaterialSwitch(this);
        backgroundReplies.setText("Reply from Fedora");
        backgroundReplies.setTextColor(ink);
        backgroundReplies.setTextSize(16);
        backgroundReplies.setMinHeight(dp(48));
        notifications.addView(backgroundReplies);
        notifications.addView(text("Mirroring keeps OwnLink connected in the background. Replies are available for messages whose notifications offer a reply action.", 14, muted));
        testAlert = button("Send test alert to Fedora", false, R.drawable.nav_alerts);
        testAlert.setOnClickListener(view -> sendTestAlert());
        notifications.addView(testAlert);
        LinearLayout phoneAlerts = section(alertsPage, "Alerts on this phone");
        phoneAlerts.addView(text("Allow OwnLink to show its background connection and file alerts on Android.", 14, muted));
        fileAlerts = button("Allow file alerts", false, R.drawable.nav_alerts);
        fileAlerts.setOnClickListener(view -> requestAlerts());
        phoneAlerts.addView(fileAlerts);

        LinearLayout transfers = section(filesPage, "File sharing");
        pick = button("Send file to Fedora", true, R.drawable.ic_upload);
        transfers.addView(pick);
        pick.setOnClickListener(view -> {
            Intent request = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            request.addCategory(Intent.CATEGORY_OPENABLE);
            request.setType("*/*");
            startActivityForResult(request, PICK_FILE);
        });
        sendShared = button("Send shared file to Fedora", true, R.drawable.ic_upload);
        transfers.addView(sendShared);
        sendShared.setOnClickListener(view -> confirmSend(sharedUri, true));
        refresh = button("Refresh files from Fedora", false, R.drawable.ic_refresh);
        transfers.addView(refresh);
        refresh.setOnClickListener(view -> refreshFiles());
        files = column();
        transfers.addView(files);
        files.addView(text("Files sent from Fedora appear here.", 15, muted));

        LinearLayout calls = section(callsPage, "Phone calls");
        callsBluetooth = text("Enable Phone calls for Fedora in your Redmi’s Bluetooth settings.", 15, muted);
        calls.addView(callsBluetooth);
        Button bluetooth = button("Bluetooth settings", false, R.drawable.ic_bluetooth);
        calls.addView(bluetooth);
        bluetooth.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        Button placeCall = button("Make a call from this phone", false, R.drawable.nav_calls);
        placeCall.setOnClickListener(view -> askNumber());
        calls.addView(placeCall);
        LinearLayout directory = section(callsPage, "Contacts and call history");
        directoryState = text("", 15, muted);
        directory.addView(directoryState);
        shareDirectory = button("Import once", true, R.drawable.ic_contacts);
        shareDirectory.setOnClickListener(view -> beginDirectoryImport());
        directory.addView(shareDirectory);

        glassDock = new LiquidGlassDock(this, screen);
        glassDock.setElevation(dp(10));
        FrameLayout.LayoutParams dock = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dock.setMargins(dp(12), 0, dp(12), dp(10));
        root.addView(glassDock, dock);
        navigation = new BottomNavigationView(this);
        navigation.setBackgroundColor(Color.TRANSPARENT);
        navigation.setElevation(0);
        navigation.setLabelVisibilityMode(NavigationBarView.LABEL_VISIBILITY_LABELED);
        navigation.setItemIconTintList(getColorStateList(R.color.own_nav_foreground));
        navigation.setItemTextColor(getColorStateList(R.color.own_nav_foreground));
        navigation.setItemActiveIndicatorColor(ColorStateList.valueOf(getColor(R.color.own_primary_container)));
        glassDock.addView(navigation, new FrameLayout.LayoutParams(-1, -2));
        String[] names = {"Status", "Alerts", "Files", "Calls"};
        int[] icons = {R.drawable.nav_status, R.drawable.nav_alerts, R.drawable.nav_files, R.drawable.nav_calls};
        for (int i = 0; i < TABS.length; i++) navigation.getMenu().add(0, TABS[i], i, names[i]).setIcon(icons[i]);
        navigation.setOnItemSelectedListener(item -> {
            for (int i = 0; i < TABS.length; i++) {
                if (TABS[i] == item.getItemId()) {
                    animateTab(i);
                    return true;
                }
            }
            return false;
        });

        toast = new OwnLinkToast(root);
        showTab(0);
        updateNetwork(null, null, false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            boolean keyboard = insets.isVisible(WindowInsetsCompat.Type.ime());
            glassDock.setVisibility(keyboard ? View.GONE : View.VISIBLE);
            if (!keyboard) glassDock.invalidateBackdrop();
            toast.setDockVisible(!keyboard);
            return insets;
        });
    }

    private LinearLayout page() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(18), dp(8), dp(18), dp(108));
        LinearLayout page = column();
        scroll.addView(page);
        pages.addView(scroll);
        return page;
    }

    private void showTab(int index) {
        if (index < 0 || index >= TABS.length) return;
        navigation.setSelectedItemId(TABS[index]);
        animateTab(index);
    }

    private void animateTab(int index) {
        if (index == activeTab) return;
        activeTab = index;
        pages.setInAnimation(OwnLinkMotion.enabled() ? OwnLinkMotion.pageIn(dp(8)) : null);
        pages.setDisplayedChild(index);
        glassDock.invalidateBackdrop();
        if (OwnLinkMotion.enabled()) glassDock.postDelayed(glassDock::invalidateBackdrop, 180);
    }

    private void handleShare(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        Uri uri;
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        } else {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri != null && "content".equals(uri.getScheme())) {
            sharedUri = uri;
            showTab(FILES_TAB);
            message("Shared file ready to send.", false);
        } else {
            message("Open a file with the OwnLink file picker.", true);
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout section(LinearLayout root, String label) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(23));
        card.setStrokeWidth(dp(1));
        card.setStrokeColor(getColor(R.color.own_outline));
        card.setCardElevation(0);
        card.setCardBackgroundColor(getColor(R.color.own_surface));
        LinearLayout box = column();
        box.setPadding(dp(16), dp(14), dp(16), dp(16));
        card.addView(box, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(12);
        root.addView(card, layout);
        TextView heading = text(label, 20, ink);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        heading.setPadding(0, 0, 0, dp(5));
        box.addView(heading);
        return box;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private EditText field(LinearLayout target, String label, int type) {
        TextInputLayout field = new TextInputLayout(this);
        field.setHint(label);
        field.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        if ((type & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD) {
            field.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        }
        TextInputEditText edit = new TextInputEditText(field.getContext());
        edit.setId(View.generateViewId());
        edit.setSingleLine(true);
        edit.setInputType(type);
        field.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(12);
        target.addView(field, layout);
        return edit;
    }

    private MaterialButton button(String label, boolean primary, int icon) {
        int style = primary ? com.google.android.material.R.attr.materialButtonStyle
                : com.google.android.material.R.attr.materialButtonOutlinedStyle;
        MaterialButton button = new OwnLinkButton(this, style);
        button.setAllCaps(false);
        button.setText(label);
        button.setMinHeight(dp(48));
        button.setCornerRadius(dp(16));
        button.setIconResource(icon);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconSize(dp(20));
        button.setPadding(dp(14), dp(6), dp(14), dp(6));
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, -2);
        spacing.topMargin = dp(5);
        button.setLayoutParams(spacing);
        return button;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void message(String value, boolean error) {
        toast.show(value, error ? OwnLinkToast.Kind.ERROR : OwnLinkToast.Kind.INFO);
    }

    private void success(String message) {
        toast.show(message, OwnLinkToast.Kind.SUCCESS);
    }

    private void checkConnection(boolean manual) {
        if (!visible || checking) return;
        main.removeCallbacks(heartbeat);
        Connection connection = Connection.saved(this);
        if (connection == null) {
            updateNetwork(null, null, false);
            return;
        }
        checking = true;
        boolean showProgress = manual || lastVerified == 0 || System.currentTimeMillis() - lastVerified > 25000;
        if (showProgress) {
            connectionProgress.setVisibility(View.VISIBLE);
            checkNow.setEnabled(false);
        }
        if (manual) message("Checking Fedora…", false);
        if (lastVerified == 0 || System.currentTimeMillis() - lastVerified > 25000) {
            networkTitle.setText("Checking connection…");
        }
        statusWorker.execute(() -> {
            Connection.RemoteStatus status;
            try {
                status = connection.check();
            } catch (IOException | JSONException error) {
                status = null;
            }
            Connection.RemoteStatus result = status;
            main.post(() -> {
                checking = false;
                connectionProgress.setVisibility(View.INVISIBLE);
                if (!visible || isDestroyed()) return;
                updateAlertControls();
                if (connection.sameAs(Connection.saved(this))) {
                    boolean wasOnline = online;
                    updateNetwork(connection, result, result != null);
                    if (result != null && (!wasOnline || manual)) success("Device connected");
                    if (result == null && (wasOnline || manual)) message("Could not reach Fedora.", true);
                }
                main.postDelayed(heartbeat, STATUS_INTERVAL_MS);
            });
        });
    }

    private void updateNetwork(Connection connection, Connection.RemoteStatus remote, boolean connected) {
        if (connection == null || !connection.sameAs(checkedConnection)) {
            lastVerified = 0;
            checkedConnection = connection;
            directoryImported = false;
        }
        if (remote != null && !busy) directoryImported = remote.directoryImported;
        updateDirectoryControls(connection != null);
        boolean changed = online != connected;
        online = connected;
        checkNow.setVisibility(connection == null ? View.GONE : View.VISIBLE);
        checkNow.setEnabled(connection != null && !checking);
        networkState.setText(connected ? "Connected" : connection == null ? "Ready to pair" : "Offline");
        int stateColor = connected ? OwnLinkStyle.MINT : 0xffd7e5ff;
        networkState.setTextColor(stateColor);
        networkState.setChipIconTint(ColorStateList.valueOf(stateColor));
        networkState.setChipIconResource(connected ? R.drawable.ic_synced : R.drawable.ic_offline);
        if (changed) OwnLinkMotion.connectionChanged(networkState);
        if (connection == null) {
            networkTitle.setText("Connect to Fedora");
            networkDetails.setText("Connect your phone and Fedora to the same Wi-Fi or hotspot.");
        } else if (connected) {
            lastVerified = System.currentTimeMillis();
            String name = remote == null ? "Fedora" : remote.name;
            networkTitle.setText(name);
            networkDetails.setText(connection.pin.isEmpty() ? "Connected over the internet" : "Connected on your local network");
        } else {
            networkTitle.setText("Fedora offline");
            if (lastVerified != 0) {
                String time = DateFormat.getTimeFormat(this).format(new Date(lastVerified));
                networkDetails.setText("Last checked in at " + time + ". Check your network and try again.");
            } else {
                networkDetails.setText(connection.pin.isEmpty() ? "Check that Tailscale is connected on both devices." :
                        "Check that both devices are on the same Wi-Fi or Redmi hotspot.");
            }
        }
        String phoneAudio = remote != null && "connected".equals(remote.bluetooth)
                ? "Fedora reports that Bluetooth calling is connected."
                : "Enable Phone calls for the Fedora device in your Redmi’s Bluetooth settings.";
        bluetoothState.setText(phoneAudio);
        callsBluetooth.setText(phoneAudio);
        glassDock.invalidateBackdrop();
    }

    private void paired(Connection connection, Connection.RemoteStatus status) {
        seenFiles.clear();
        updateNetwork(connection, status, true);
        showTab(0);
        success("Device connected");
        checkConnection(false);
        PhoneNotifications.refreshActive();
        resumeBackgroundSync();
    }

    private void updateControls() {
        boolean linked = Connection.saved(this) != null;
        updateAlertControls();
        connect.setEnabled(!busy);
        server.setEnabled(!busy);
        key.setEnabled(!busy);
        pick.setEnabled(linked && !busy);
        sendShared.setVisibility(sharedUri == null ? View.GONE : View.VISIBLE);
        sendShared.setEnabled(linked && !busy);
        refresh.setEnabled(linked && !busy);
        scan.setEnabled(!busy);
        nearby.setEnabled(!busy);
        updateDirectoryControls(linked);
        for (int i = 0; i < files.getChildCount(); i++) files.getChildAt(i).setEnabled(!busy);
    }

    private void updateAlertControls() {
        boolean allowed = ReplySession.notificationAccess(this);
        boolean linked = Connection.saved(this) != null;
        boolean mirroring = ReplySession.mirroring(this);
        if (!linked) {
            accessState.setText("Pair with Fedora in Status to send notifications and replies.");
        } else if (!allowed) {
            accessState.setText("Turn on OwnLink in Android’s Notification access settings to sync alerts from other apps.");
        } else if (!PhoneNotifications.connected()) {
            accessState.setText("Notification access granted. Waiting for Android to connect the listener.");
        } else {
            accessState.setText(mirroring ? "Notification mirroring is on." : "Notification access granted. Turn on mirroring or replies.");
        }
        notificationAccess.setText(allowed ? "Manage notification access" : "Allow notification access");
        boolean canAskForAlerts = Build.VERSION.SDK_INT >= 33
                && !getSystemService(NotificationManager.class).areNotificationsEnabled()
                && !permissionRemembered(Manifest.permission.POST_NOTIFICATIONS);
        fileAlerts.setText(canAskForAlerts ? "Allow OwnLink alerts" : "OwnLink alert settings");
        testAlert.setEnabled(linked && !busy);
        updatingAlertControls = true;
        mirror.setChecked(mirroring);
        backgroundReplies.setChecked(mirroring && !ReplySession.client(this).isEmpty());
        updatingAlertControls = false;
    }

    private void enableAlerts(int setup) {
        if (Connection.saved(this) == null) {
            updateAlertControls();
            showTab(0);
            message("Pair with Fedora in Status to sync alerts. Bluetooth calling uses a separate connection.", true);
            return;
        }
        if (!ReplySession.notificationAccess(this)) {
            pendingAlertSetup = setup;
            updateAlertControls();
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            return;
        }
        try {
            boolean replies = setup == ENABLE_REPLIES;
            ReplySession.enable(this, replies);
            success(replies ? "Mirroring and replies enabled." : "Background notification sync enabled.");
        } catch (IllegalStateException | SecurityException error) {
            message("Android couldn’t start background sync. Reopen OwnLink to try again.", true);
        }
        updateAlertControls();
    }

    private void resumeBackgroundSync() {
        try {
            ReplySession.resume(this);
        } catch (IllegalStateException | SecurityException error) {
            message("Android couldn’t start background sync. Reopen OwnLink to try again.", true);
        }
    }

    private void sendTestAlert() {
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        run("Sending a test alert…", () -> {
            connection.notify(new JSONObject().put("key", UUID.randomUUID().toString())
                    .put("app", "OwnLink").put("title", "Test alert")
                    .put("body", "Your phone reached Fedora."));
            return () -> success("Fedora accepted the test alert. Open Alerts on Fedora to see it.");
        });
    }

    private void openScanner(String host) {
        selectedHost = host;
        startActivityForResult(new Intent(this, QRScanner.class), SCAN_QR);
    }

    private void requestAlerts() {
        if (Build.VERSION.SDK_INT >= 33 && !PhoneData.granted(this, Manifest.permission.POST_NOTIFICATIONS)
                && requestPermissionOnce(Manifest.permission.POST_NOTIFICATIONS, ALLOW_ALERTS)) return;
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    private boolean permissionRemembered(String permission) {
        return Connection.preferences(this).getBoolean(PERMISSION_ASKED + permission, false);
    }

    private void rememberPermission(String permission) {
        if (!permissionRemembered(permission)) {
            Connection.preferences(this).edit().putBoolean(PERMISSION_ASKED + permission, true).apply();
        }
    }

    private boolean requestPermissionOnce(String permission, int request) {
        if (permissionRemembered(permission)) return false;
        rememberPermission(permission);
        requestPermissions(new String[]{permission}, request);
        return true;
    }

    private void openAppPermissions() {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
    }

    private void updateDirectoryControls(boolean linked) {
        shareDirectory.setEnabled(linked && !busy);
        shareDirectory.setText(directoryImported ? "Import again" : "Import once");
        directoryState.setText(directoryImported
                ? "Fedora has a saved copy. You can clear it from the Calls tab on Fedora."
                : "Copy contacts and recent calls to Fedora once. You choose when to import again.");
    }

    private void beginDirectoryImport() {
        if (directoryImported) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Replace the saved copy?")
                    .setMessage("Fedora will keep the contacts and recent calls that OwnLink can access now.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Import again", (dialog, which) -> requestDirectoryAccess())
                    .show();
        } else {
            requestDirectoryAccess();
        }
    }

    private void requestDirectoryAccess() {
        if (Connection.saved(this) == null || busy) return;
        SharedPreferences prefs = Connection.preferences(this);
        SharedPreferences.Editor choices = prefs.edit();
        ArrayList<String> needed = new ArrayList<>();
        for (String permission : DIRECTORY_PERMISSIONS) {
            String key = DIRECTORY_PERMISSION_ASKED + permission;
            if (!prefs.getBoolean(key, false)) {
                if (!PhoneData.granted(this, permission)) needed.add(permission);
                choices.putBoolean(key, true);
            }
        }
        choices.apply();
        if (needed.isEmpty()) {
            importDirectory();
        } else {
            requestPermissions(needed.toArray(new String[0]), ALLOW_DIRECTORY);
        }
    }

    private void importDirectory() {
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        if (!PhoneData.granted(this, Manifest.permission.READ_CONTACTS)
                && !PhoneData.granted(this, Manifest.permission.READ_CALL_LOG)) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Choose phone data access")
                    .setMessage("Allow contacts or call history in Android settings, then return to import.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Open settings", (dialog, which) -> openAppPermissions())
                    .show();
            return;
        }
        run("Importing phone data…", () -> {
            boolean contacts = PhoneData.granted(this, Manifest.permission.READ_CONTACTS);
            boolean history = PhoneData.granted(this, Manifest.permission.READ_CALL_LOG);
            if (!contacts && !history) throw new IOException("Allow contacts or call history in Android settings.");
            connection.shareDirectory(PhoneData.read(this, contacts, history));
            return () -> {
                directoryImported = true;
                updateDirectoryControls(true);
                success(contacts && history ? "Imported contacts and call history." :
                        contacts ? "Imported contacts. Call history access is off." :
                                "Imported call history. Contacts access is off.");
            };
        });
    }

    private void askNumber() {
        LinearLayout dialogBody = column();
        dialogBody.setPadding(dp(22), 0, dp(22), 0);
        EditText dial = field(dialogBody, "Phone number", InputType.TYPE_CLASS_PHONE);
        new MaterialAlertDialogBuilder(this).setTitle("Call from this phone").setView(dialogBody)
                .setNegativeButton("Cancel", null).setPositiveButton("Call", (dialog, clicked) -> {
                    String number = dial.getText().toString().replaceAll("[ .()–-]", "");
                    if (!number.matches("\\+?[0-9]{1,32}")) {
                        message("Enter a phone number with digits and an optional leading +.", true);
                        return;
                    }
                    callWithPermission(number);
                }).show();
    }

    private void callWithPermission(String number) {
        if (PhoneData.granted(this, Manifest.permission.CALL_PHONE)) {
            dialNumber(number);
            return;
        }
        pendingNumber = number;
        if (requestPermissionOnce(Manifest.permission.CALL_PHONE, ALLOW_CALL)) return;
        pendingNumber = null;
        new MaterialAlertDialogBuilder(this)
                .setTitle("Allow phone calls")
                .setMessage("Enable the Phone permission for OwnLink in Android settings, then dial again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open settings", (dialog, which) -> openAppPermissions())
                .show();
    }

    private void dialNumber(String number) {
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            message("Allow phone calls before dialing.", true);
            return;
        }
        try {
            getSystemService(TelecomManager.class).placeCall(Uri.fromParts("tel", number, null), new Bundle());
        } catch (RuntimeException failed) {
            message("The phone could not place the call. Check your SIM and phone permissions.", true);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        updateControls();
        if (code == ALLOW_DIRECTORY && grants.length > 0) {
            if (PhoneData.granted(this, Manifest.permission.READ_CONTACTS)
                    || PhoneData.granted(this, Manifest.permission.READ_CALL_LOG)) {
                importDirectory();
            } else {
                message("Import skipped. Allow access in Android settings if you want to import later.", false);
            }
        }
        if (code == ALLOW_CALL && pendingNumber != null) {
            String number = pendingNumber;
            pendingNumber = null;
            if (PhoneData.granted(this, Manifest.permission.CALL_PHONE)) dialNumber(number);
            else if (grants.length > 0) message("Call canceled. You can allow phone calls in Android settings.", false);
        }
        if (code == ALLOW_ALERTS && grants.length > 0 && PhoneData.granted(this, Manifest.permission.POST_NOTIFICATIONS)) {
            success("OwnLink can now show file alerts on this phone.");
        }
    }

    private void connect() {
        final Connection entered;
        try {
            entered = Connection.parse(server.getText().toString(), key.getText().toString());
        } catch (IOException ex) {
            message(ex.getMessage(), true);
            return;
        }
        run("Connecting to Fedora…", () -> {
            Connection.RemoteStatus remote = entered.check();
            entered.save(this);
            return () -> paired(entered, remote);
        });
    }

    private void refreshFiles() {
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        run("Checking files on Fedora…", () -> {
            JSONArray list = connection.files();
            return () -> renderFiles(list);
        });
    }

    private void renderFiles(JSONArray list) {
        files.removeAllViews();
        if (list.length() == 0) files.addView(text("No files waiting on Fedora.", 15, muted));
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;
            String id = entry.optString("id");
            String name = entry.optString("name");
            long size = entry.optLong("size", -1);
            if (!id.matches("[0-9a-f]{32}") || name.isEmpty() || size < 0 || size > Connection.MAX_FILE) continue;
            Button download = button(name + " · " + formatSize(size), false, R.drawable.ic_download);
            download.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            download.setContentDescription("Save " + name + " to this phone");
            download.setOnClickListener(view -> pickDownload(id, name, size));
            files.addView(download);
        }
        postFileAlert(list);
        success(list.length() == 0 ? "No files waiting on Fedora." : "Files updated.");
    }

    private void postFileAlert(JSONArray list) {
        int newFiles = 0;
        Set<String> currentFiles = new HashSet<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject file = list.optJSONObject(i);
            if (file == null) continue;
            String id = file.optString("id");
            if (currentFiles.add(id) && !seenFiles.contains(id)) newFiles++;
        }
        seenFiles.clear();
        seenFiles.addAll(currentFiles);
        if (newFiles == 0) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        manager.createNotificationChannel(new NotificationChannel("files", "Files from Fedora", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        manager.notify(1, new Notification.Builder(this, "files").setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Files ready in OwnLink")
                .setContentIntent(tap).setAutoCancel(true)
                .setContentText(newFiles == 1 ? "One new file from Fedora" : newFiles + " new files from Fedora").build());
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1 << 20) return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
        if (bytes >= 1 << 10) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return bytes + " B";
    }

    private void pickDownload(String id, String name, long size) {
        downloadId = id;
        downloadName = name;
        downloadSize = size;
        Intent request = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        request.addCategory(Intent.CATEGORY_OPENABLE);
        request.setType("application/octet-stream");
        request.putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(request, SAVE_FILE);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == SCAN_QR) {
            String expected = selectedHost;
            selectedHost = null;
            if (result == RESULT_OK && data != null && data.getStringExtra("qr") != null) {
                String qr = data.getStringExtra("qr");
                run("Pairing with Fedora…", () -> {
                    Connection connection = Connection.pair(qr, expected);
                    connection.save(this);
                    return () -> paired(connection, null);
                });
            } else if (data != null && data.getStringExtra("error") != null) {
                message(data.getStringExtra("error"), true);
            }
            return;
        }
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (code == PICK_FILE && uri != null) confirmSend(uri, false);
        if (code == SAVE_FILE) {
            if (uri != null && downloadId != null) saveDownload(uri, downloadId, downloadName, downloadSize);
            downloadId = null;
            downloadName = null;
        }
    }

    private void confirmSend(Uri uri, boolean fromShareSheet) {
        if (uri == null) return;
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        run("Sending file to Fedora…", () -> {
            String name = "shared-file";
            long size = -1;
            try (Cursor meta = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (meta != null && meta.moveToFirst()) {
                    int label = meta.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int length = meta.getColumnIndex(OpenableColumns.SIZE);
                    if (label >= 0 && !meta.isNull(label)) name = meta.getString(label);
                    if (length >= 0 && !meta.isNull(length)) size = meta.getLong(length);
                }
            }
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Could not open the selected file.");
                connection.upload(name, size, input);
            }
            String sent = name;
            return () -> {
                if (fromShareSheet && uri.equals(sharedUri)) sharedUri = null;
                updateControls();
                success("Sent " + sent + " to Fedora.");
            };
        });
    }

    private void saveDownload(Uri uri, String id, String name, long size) {
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        run("Downloading " + name + "…", () -> {
            try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("Could not open the destination.");
                connection.download(id, size, output);
            } catch (IOException | RuntimeException error) {
                try {
                    DocumentsContract.deleteDocument(getContentResolver(), uri);
                } catch (Exception ignored) {
                    // Some file providers do not support removing incomplete documents.
                }
                throw error;
            }
            return () -> success("Saved " + name + ".");
        });
    }

    private interface Job {
        Runnable run() throws IOException, JSONException;
    }

    private void run(String progress, Job job) {
        if (busy) return;
        busy = true;
        updateControls();
        message(progress, false);
        work.execute(() -> {
            Runnable next;
            try {
                next = job.run();
            } catch (UnknownHostException | ConnectException | SocketTimeoutException error) {
                next = () -> message("Could not reach Fedora. Check the Wi-Fi, hotspot, or Tailscale connection.", true);
            } catch (SSLException error) {
                next = () -> message("Could not verify Fedora’s HTTPS connection. Scan a fresh QR code or check the Tailscale URL.", true);
            } catch (IOException error) {
                next = () -> message(error.getMessage(), true);
            } catch (JSONException error) {
                next = () -> message("Fedora sent an unexpected response.", true);
            } catch (SecurityException error) {
                next = () -> message("Android denied access. Check permissions or choose the file again.", true);
            }
            Runnable completed = next;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                updateControls();
                completed.run();
            });
        });
    }
}
