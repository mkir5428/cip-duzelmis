package com.asistan.cip;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.provider.Settings;
import android.telephony.SmsManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.InputType;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.util.Base64;
import android.util.Log;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.OpenableColumns;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class MainActivity extends Activity {
    private static final int REQUEST_MICROPHONE = 41;
    private static final int REQUEST_WAKE_MICROPHONE = 42;
    private static final int REQUEST_NOTIFICATIONS = 43;
    private static final int REQUEST_OPEN_FILE = 51;
    private static final int REQUEST_PICK_CALL = 52;
    private static final int REQUEST_PICK_SMS = 53;
    private static final int REQUEST_NATIVE_ACTIVITY = 54;
    private static final int REQUEST_TRANSFER_SAVE = 55;
    private static final int REQUEST_TRANSFER_UPLOAD = 56;
    private static final int REQUEST_DEVICE_CONTACTS = 57;
    private static final int REQUEST_DEVICE_CALL = 58;
    private static final int REQUEST_DEVICE_SMS = 59;
    private static final int REQUEST_DEVICE_LOCATION = 60;
    private static final long TRANSFER_POLL_INTERVAL_MS = 5000L;
    private static final long LOCATION_FIX_TIMEOUT_MS = 20000L;
    private static final String PREFERENCES = "cip_settings";
    private static final String KEY_SERVER_URL = "server_url";
    private static final String KEY_SESSION = "session_id";
    private static final String KEY_API_SECRET = "encrypted_api_key";
    private static final String KEYSTORE_ALIAS = "cip_api_key";

    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ConversationHistory conversationHistory = ConversationHistory.shared();
    private SharedPreferences preferences;
    private LinearLayout mainRoot;
    private LinearLayout conversation;
    private ScrollView conversationScroll;
    private EditText messageInput;
    private Button sendButton;
    private Button recordButton;
    private Button wakeWordButton;
    private TextView wakeIndicator;
    private TextView wakeStatus;
    private TextView assistantThinking;
    private TextView transferStatus;
    private Button transferToggleButton;
    private LinearLayout transferContent;
    private LinearLayout transferActionsContainer;
    private LinearLayout transferCard;
    private MediaRecorder recorder;
    private File recordingFile;
    private boolean recording;
    private boolean busy;
    private TextToSpeech textToSpeech;
    private boolean ttsReady;
    private boolean wakeReceiverRegistered;
    private boolean transferPollInProgress;
    private boolean transferPollEnabled;
    private boolean transferUploadBusy;
    private boolean transferExpanded;
    private TransferCredentialStore transferCredentialStore;
    private final WindowsActionApproval transferApproval = new AndroidBiometricApproval();
    private final Handler transferHandler = new Handler(Looper.getMainLooper());
    private final Handler assistantStatusHandler = new Handler(Looper.getMainLooper());
    private final Handler locationHandler = new Handler(Looper.getMainLooper());
    private int assistantThinkingDots;
    private TransferAction transferActionAwaitingSave;
    private File transferDownloadFile;
    private TransferAction transferActionAwaitingUpload;
    private File transferUploadFile;
    private DeviceCommandRouter.Result pendingDeviceAction;
    private LocationManager locationManager;
    private LocationListener locationListener;
    private CancellationSignal locationCancellation;
    private Runnable locationTimeout;
    private boolean locationRequestActive;

    private final Runnable transferPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (transferPollEnabled) {
                pollTransferActions(false);
                transferHandler.postDelayed(this, TRANSFER_POLL_INTERVAL_MS);
            }
        }
    };

    private final Runnable assistantThinkingRunnable = new Runnable() {
        @Override
        public void run() {
            if (!busy || assistantThinking == null) {
                return;
            }
            assistantThinkingDots = (assistantThinkingDots + 1) % 4;
            assistantThinking.setText("Çip düşünüyor" + ".".repeat(assistantThinkingDots));
            assistantStatusHandler.postDelayed(this, 450);
        }
    };

    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (WakeWordService.ACTION_STATUS.equals(intent.getAction())) {
                updateWakeStatus(intent.getStringExtra(WakeWordService.EXTRA_STATUS));
            } else if (WakeWordService.ACTION_COMMAND.equals(intent.getAction())) {
                showWakeCommandStarted(intent.getStringExtra(WakeWordService.EXTRA_COMMAND));
            } else if (WakeWordService.ACTION_LOCAL_COMMAND.equals(intent.getAction())) {
                String command = intent.getStringExtra(WakeWordService.EXTRA_COMMAND);
                preferences.edit().remove(WakeWordService.PENDING_NATIVE_COMMAND).apply();
                handleAssistantCommand(command);
            } else if (WakeWordService.ACTION_RESULT.equals(intent.getAction())) {
                showWakeCommandResult(
                        intent.getStringExtra(WakeWordService.EXTRA_COMMAND),
                        intent.getStringExtra(WakeWordService.EXTRA_ANSWER));
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE);
        transferCredentialStore = new TransferCredentialStore(preferences);
        if (preferences.getString(KEY_SESSION, null) == null) {
            preferences.edit().putString(KEY_SESSION, UUID.randomUUID().toString()).apply();
        }
        buildScreen();
        textToSpeech = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int languageStatus = textToSpeech.setLanguage(new Locale("tr", "TR"));
                ttsReady = languageStatus != TextToSpeech.LANG_MISSING_DATA
                        && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED;
            }
        });
        textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
            }

            @Override
            public void onDone(String utteranceId) {
                runOnUiThread(MainActivity.this::resumeWakeWordServiceIfActive);
            }

            @Override
            public void onError(String utteranceId) {
                runOnUiThread(MainActivity.this::resumeWakeWordServiceIfActive);
            }
        });
        if (preferences.getString(KEY_SERVER_URL, "").isEmpty() || !hasApiKey()) {
            showSettings();
        }
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        mainRoot = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable canvasBackground = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{
                        getColor(R.color.palette_background_glow),
                        getColor(R.color.palette_background)});
        root.setBackground(canvasBackground);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(14), dp(14), dp(14));
        android.graphics.drawable.Drawable headerBackground =
                getDrawable(R.drawable.bg_premium_header).mutate();
        header.setBackground(headerBackground);
        header.setElevation(dp(4));
        LinearLayout titleBlock = new LinearLayout(this);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.screen_title);
        title.setTextSize(28);
        title.setTextColor(getColor(R.color.palette_text_header));
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        titleBlock.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.screen_subtitle);
        subtitle.setTextSize(13);
        subtitle.setTextColor(getColor(R.color.palette_text_secondary));
        titleBlock.addView(subtitle);
        header.addView(titleBlock, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = new Button(this);
        settings.setText(R.string.settings_button);
        styleButton(settings, 0x33000000, getColor(R.color.palette_text_header), 0x66FFFFFF);
        settings.setContentDescription(getString(R.string.settings_content_description));
        settings.setOnClickListener(view -> showSettings());
        header.addView(settings);
        root.addView(header);

        LinearLayout chatPanel = new LinearLayout(this);
        chatPanel.setOrientation(LinearLayout.VERTICAL);
        chatPanel.setPadding(dp(14), dp(12), dp(14), dp(10));
        chatPanel.setBackground(surfaceBackground());
        chatPanel.setElevation(dp(2));
        LinearLayout chatHeader = new LinearLayout(this);
        chatHeader.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView assistantLogo = new android.widget.ImageView(this);
        assistantLogo.setImageResource(R.drawable.ic_cip_legacy);
        assistantLogo.setContentDescription("Çip logosu");
        chatHeader.addView(assistantLogo, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView conversationTitle = new TextView(this);
        conversationTitle.setText(R.string.screen_title);
        conversationTitle.setTextSize(17);
        conversationTitle.setTextColor(getColor(R.color.palette_text_primary));
        conversationTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        conversationTitle.setPadding(dp(8), 0, 0, 0);
        chatHeader.addView(conversationTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView onlineLabel = new TextView(this);
        onlineLabel.setText(R.string.conversation_ready);
        onlineLabel.setTextSize(12);
        onlineLabel.setTextColor(getColor(R.color.palette_success));
        onlineLabel.setPadding(dp(10), dp(5), dp(10), dp(5));
        onlineLabel.setBackground(roundedBackground(getColor(R.color.palette_success_surface),
                dp(14), getColor(R.color.palette_border_success)));
        chatHeader.addView(onlineLabel);
        chatPanel.addView(chatHeader);

        assistantThinking = new TextView(this);
        assistantThinking.setText("Çip düşünüyor…");
        assistantThinking.setTextSize(13);
        assistantThinking.setTextColor(getColor(R.color.palette_accent));
        assistantThinking.setPadding(dp(6), dp(6), dp(6), dp(2));
        assistantThinking.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        assistantThinking.setVisibility(View.GONE);
        chatPanel.addView(assistantThinking);

        conversation = new LinearLayout(this);
        conversation.setOrientation(LinearLayout.VERTICAL);
        conversation.setPadding(dp(4), dp(12), dp(4), dp(8));
        conversationScroll = new ScrollView(this);
        conversationScroll.setFillViewport(true);
        conversationScroll.setClipToPadding(false);
        conversationScroll.addView(conversation);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1);
        scrollParams.topMargin = dp(4);
        chatPanel.addView(conversationScroll, scrollParams);
        LinearLayout.LayoutParams chatParams = new LinearLayout.LayoutParams(-1, 0, 1);
        chatParams.bottomMargin = dp(12);
        root.addView(chatPanel, chatParams);
        if (conversationHistory.entries().isEmpty()) {
            renderMessage("Çip", getString(R.string.welcome_message));
        } else {
            for (ConversationHistory.Entry entry : conversationHistory.entries()) {
                renderMessage(entry.sender, entry.text);
            }
        }

        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.VERTICAL);
        composer.setPadding(dp(8), dp(6), dp(8), dp(6));
        composer.setBackground(surfaceBackground());
        composer.setElevation(dp(2));
        LinearLayout messageRow = new LinearLayout(this);
        messageRow.setGravity(Gravity.CENTER_VERTICAL);
        Button attachmentButton = new Button(this);
        attachmentButton.setText("+");
        attachmentButton.setTextSize(26);
        attachmentButton.setContentDescription(getString(R.string.attachment_content_description));
        styleButton(attachmentButton, getColor(R.color.palette_surface_input),
                getColor(R.color.palette_text_secondary), getColor(R.color.palette_border));
        LinearLayout.LayoutParams attachmentParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        attachmentParams.rightMargin = dp(6);
        messageRow.addView(attachmentButton, attachmentParams);
        attachmentButton.setOnClickListener(view -> showAttachmentMenu());
        messageInput = new EditText(this);
        messageInput.setHint(R.string.message_hint);
        messageInput.setMinLines(1);
        messageInput.setMaxLines(4);
        messageInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        messageInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        messageInput.setTextSize(16);
        messageInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        messageInput.setTextColor(getColor(R.color.palette_text_primary));
        messageInput.setHintTextColor(getColor(R.color.palette_text_muted));
        messageInput.setBackground(roundedBackground(getColor(R.color.palette_surface_input),
                dp(18), getColor(R.color.palette_border)));
        messageInput.setContentDescription(getString(R.string.message_content_description));
        messageRow.addView(messageInput, new LinearLayout.LayoutParams(0, -2, 1));
        recordButton = new Button(this);
        recordButton.setText(R.string.record_button);
        recordButton.setTextSize(20);
        recordButton.setContentDescription(getString(R.string.record_content_description));
        styleButton(recordButton, getColor(R.color.palette_surface_raised),
                getColor(R.color.palette_text_primary), getColor(R.color.palette_border));
        LinearLayout.LayoutParams recordParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        recordParams.leftMargin = dp(6);
        messageRow.addView(recordButton, recordParams);
        recordButton.setOnClickListener(view -> toggleRecording());
        sendButton = new Button(this);
        sendButton.setText(R.string.send_button);
        styleButton(sendButton, getColor(R.color.palette_primary),
                getColor(R.color.palette_text_header), 0x00FFFFFF);
        sendButton.setContentDescription(getString(R.string.send_content_description));
        sendButton.setOnClickListener(view -> sendText());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        sendParams.leftMargin = dp(6);
        messageRow.addView(sendButton, sendParams);
        composer.addView(messageRow);
        messageInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendText();
                return true;
            }
            return false;
        });

        LinearLayout.LayoutParams composerParams = new LinearLayout.LayoutParams(-1, -2);
        composerParams.bottomMargin = dp(4);
        root.addView(composer, composerParams);

        transferCard = new LinearLayout(this);
        transferCard.setOrientation(LinearLayout.VERTICAL);
        transferCard.setPadding(dp(12), dp(8), dp(12), dp(8));
        transferCard.setBackground(surfaceBackground());
        transferCard.setElevation(dp(2));
        LinearLayout transferHeader = new LinearLayout(this);
        transferHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView transferTitle = new TextView(this);
        transferTitle.setText(R.string.transfer_title);
        transferTitle.setTextSize(14);
        transferTitle.setTextColor(getColor(R.color.palette_text_primary));
        transferTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        transferHeader.addView(transferTitle, new LinearLayout.LayoutParams(0, -2, 1));
        Button pairButton = new Button(this);
        pairButton.setText(R.string.transfer_pair_button);
        styleButton(pairButton, getColor(R.color.palette_surface_input),
                getColor(R.color.palette_text_secondary), getColor(R.color.palette_border));
        pairButton.setContentDescription(getString(R.string.transfer_pair_content_description));
        pairButton.setOnClickListener(view -> showTransferPairingDialog());
        transferHeader.addView(pairButton);
        transferToggleButton = new Button(this);
        transferToggleButton.setText(R.string.transfer_details_show);
        styleButton(transferToggleButton, getColor(R.color.palette_surface_raised),
                getColor(R.color.palette_text_secondary), getColor(R.color.palette_border));
        transferToggleButton.setOnClickListener(view -> setTransferExpanded(!transferExpanded));
        transferHeader.addView(transferToggleButton);
        transferCard.addView(transferHeader);

        transferStatus = new TextView(this);
        transferStatus.setText(R.string.transfer_status_unpaired);
        transferStatus.setTextSize(12);
        transferStatus.setTextColor(getColor(R.color.palette_text_secondary));
        transferStatus.setPadding(dp(4), dp(2), dp(4), dp(4));
        transferCard.addView(transferStatus);

        transferContent = new LinearLayout(this);
        transferContent.setOrientation(LinearLayout.VERTICAL);
        LinearLayout transferButtons = new LinearLayout(this);
        transferButtons.setGravity(Gravity.CENTER);
        Button refreshTransfers = new Button(this);
        refreshTransfers.setText(R.string.transfer_refresh);
        styleButton(refreshTransfers, getColor(R.color.palette_success_surface),
                getColor(R.color.palette_success), getColor(R.color.palette_border_success));
        refreshTransfers.setOnClickListener(view -> pollTransferActions(true));
        transferButtons.addView(refreshTransfers, new LinearLayout.LayoutParams(0, -2, 1));
        Button revokePairing = new Button(this);
        revokePairing.setText(R.string.transfer_revoke);
        styleButton(revokePairing, getColor(R.color.palette_danger_surface),
                getColor(R.color.palette_danger), getColor(R.color.palette_border_danger));
        revokePairing.setOnClickListener(view -> revokeTransferPairing());
        LinearLayout.LayoutParams revokeParams = new LinearLayout.LayoutParams(0, -2, 1);
        revokeParams.leftMargin = dp(8);
        transferButtons.addView(revokePairing, revokeParams);
        transferContent.addView(transferButtons);
        Button sendFileToPc = new Button(this);
        sendFileToPc.setText(R.string.transfer_send_file);
        styleButton(sendFileToPc, getColor(R.color.palette_surface_input),
                getColor(R.color.palette_text_secondary), getColor(R.color.palette_border));
        sendFileToPc.setOnClickListener(view -> startPhoneUploadPicker(null));
        transferContent.addView(sendFileToPc);

        ScrollView transferActionScroll = new ScrollView(this);
        transferActionsContainer = new LinearLayout(this);
        transferActionsContainer.setOrientation(LinearLayout.VERTICAL);
        transferActionScroll.addView(transferActionsContainer);
        transferContent.addView(transferActionScroll, new LinearLayout.LayoutParams(-1, dp(112)));
        transferCard.addView(transferContent);
        LinearLayout.LayoutParams transferParams = new LinearLayout.LayoutParams(-1, -2);
        transferParams.topMargin = dp(10);
        transferCard.setVisibility(View.GONE);
        root.addView(transferCard, transferParams);
        setTransferExpanded(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                boolean keyboardVisible = insets.isVisible(WindowInsets.Type.ime());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                int bottomInset = keyboardVisible ? Math.max(safe.bottom, ime.bottom) : safe.bottom;
                root.setPadding(dp(16) + safe.left, dp(12) + safe.top,
                        dp(16) + safe.right, dp(12) + bottomInset);
                return insets;
            });
        }
        setContentView(root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.requestApplyInsets();
        }
    }

    private void setTransferExpanded(boolean expanded) {
        transferExpanded = expanded;
        if (transferContent != null) {
            transferContent.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }
        if (transferToggleButton != null) {
            transferToggleButton.setText(expanded
                    ? R.string.transfer_details_hide : R.string.transfer_details_show);
            transferToggleButton.setContentDescription(getString(expanded
                    ? R.string.transfer_details_hide_content_description
                    : R.string.transfer_details_show_content_description));
        }
    }

    private GradientDrawable roundedBackground(int color, int radius, int strokeColor) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(radius);
        if (Color.alpha(strokeColor) != 0) {
            background.setStroke(dp(1), strokeColor);
        }
        return background;
    }

    private GradientDrawable surfaceBackground() {
        return roundedBackground(getColor(R.color.palette_surface), dp(22),
                getColor(R.color.palette_border));
    }

    private void styleButton(Button button, int background, int foreground, int stroke) {
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setTextColor(foreground);
        button.setTypeface(null, android.graphics.Typeface.BOLD);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable shape = roundedBackground(background, dp(16), stroke);
        GradientDrawable rippleMask = roundedBackground(Color.WHITE, dp(16), 0x00FFFFFF);
        int rippleColor = (foreground & 0x00FFFFFF) | 0x33000000;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor),
                shape, rippleMask));
        button.setElevation(0);
    }

    private void showAttachmentMenu() {
        String[] actions = getResources().getStringArray(R.array.attachment_actions);
        String[] glyphs = {"▧", "▣", "↔", "◉", "✉", "⌖", "⌕", "♫", "◇", "▦"};
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(18), dp(12), dp(18), dp(18));
        sheet.setBackground(roundedBackground(getColor(R.color.palette_surface), dp(28),
                getColor(R.color.palette_border_subtle)));

        View handle = new View(this);
        GradientDrawable handleShape = new GradientDrawable();
        handleShape.setColor(getColor(R.color.palette_border_warm));
        handleShape.setCornerRadius(dp(3));
        handle.setBackground(handleShape);
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(42), dp(4));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.bottomMargin = dp(14);
        sheet.addView(handle, handleParams);

        TextView title = new TextView(this);
        title.setText(R.string.attachment_menu_title);
        title.setTextSize(20);
        title.setTextColor(getColor(R.color.palette_text_primary));
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        sheet.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.attachment_menu_subtitle);
        subtitle.setTextSize(13);
        subtitle.setTextColor(getColor(R.color.palette_text_secondary));
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(-1, -2);
        subtitleParams.topMargin = dp(3);
        subtitleParams.bottomMargin = dp(12);
        sheet.addView(subtitle, subtitleParams);

        ScrollView actionScroll = new ScrollView(this);
        actionScroll.setFillViewport(false);
        LinearLayout actionList = new LinearLayout(this);
        actionList.setOrientation(LinearLayout.VERTICAL);
        actionScroll.addView(actionList);
        int listHeight = Math.min(dp(440), (int) (getResources().getDisplayMetrics().heightPixels * 0.48f));
        sheet.addView(actionScroll, new LinearLayout.LayoutParams(-1, listHeight));
        List<View> actionRows = new ArrayList<>();
        for (int i = 0; i < actions.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(6), dp(14), dp(6));
            row.setFocusable(true);
            row.setClickable(true);
            row.setContentDescription(actions[i]);
            int fill = getColor(R.color.palette_surface_raised);
            int outline = i < 3 ? getColor(R.color.palette_border_warm)
                    : getColor(R.color.palette_border);
            GradientDrawable rowShape = roundedBackground(fill, dp(17), outline);
            GradientDrawable rowMask = roundedBackground(Color.WHITE, dp(17), 0x00FFFFFF);
            row.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(getColor(R.color.palette_primary)), rowShape, rowMask));

            TextView glyph = new TextView(this);
            glyph.setText(glyphs[i]);
            glyph.setTextSize(19);
            glyph.setGravity(Gravity.CENTER);
            glyph.setTextColor(getColor(R.color.palette_accent));
            glyph.setBackground(roundedBackground(getColor(R.color.palette_primary_soft),
                    dp(13), getColor(R.color.palette_border_subtle)));
            row.addView(glyph, new LinearLayout.LayoutParams(dp(40), dp(40)));
            TextView label = new TextView(this);
            label.setText(actions[i]);
            label.setTextSize(15);
            label.setTextColor(getColor(R.color.palette_text_primary));
            label.setPadding(dp(12), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, dp(54));
            rowParams.bottomMargin = dp(7);
            actionList.addView(row, rowParams);
            actionRows.add(row);
        }

        TextView disclosure = new TextView(this);
        disclosure.setText(R.string.capability_note);
        disclosure.setTextSize(12);
        disclosure.setTextColor(getColor(R.color.palette_text_muted));
        disclosure.setPadding(dp(12), dp(10), dp(12), dp(10));
        disclosure.setBackground(roundedBackground(getColor(R.color.palette_surface_raised),
                dp(14), getColor(R.color.palette_border_subtle)));
        LinearLayout.LayoutParams disclosureParams = new LinearLayout.LayoutParams(-1, -2);
        disclosureParams.topMargin = dp(10);
        sheet.addView(disclosure, disclosureParams);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(sheet).create();
        for (int i = 0; i < actionRows.size(); i++) {
            final int which = i;
            actionRows.get(i).setOnClickListener(view -> {
                dialog.dismiss();
                switch (which) {
                    case 0:
                        openImagePicker();
                        break;
                    case 1:
                        openDocumentPicker();
                        break;
                    case 2:
                        showTransferDialog();
                        break;
                    case 3:
                        handleAssistantCommand("kişiyi ara");
                        break;
                    case 4:
                        handleAssistantCommand("mesaj gönder");
                        break;
                    case 5:
                        showNavigationDialog();
                        break;
                    case 6:
                        showSearchDialog();
                        break;
                    case 7:
                        handleAssistantCommand("müzik aç");
                        break;
                    case 8:
                        showAppPickerDialog();
                        break;
                    case 9:
                        handleAssistantCommand("takvime etkinlik ekle");
                        break;
                    default:
                        break;
                }
            });
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(-1, -2);
            dialog.getWindow().setGravity(Gravity.BOTTOM);
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams params = dialog.getWindow().getAttributes();
            params.dimAmount = 0.62f;
            dialog.getWindow().setAttributes(params);
        }
    }

    private void openImagePicker() {
        openAssistantAttachmentPicker(
                "image/*",
                new String[]{"image/jpeg", "image/png"},
                R.string.attachment_image_picker);
    }

    private void openDocumentPicker() {
        openAssistantAttachmentPicker(
                "*/*",
                new String[]{"application/pdf", "text/plain"},
                R.string.attachment_document_picker);
    }

    private void openAssistantAttachmentPicker(String type, String[] mimeTypes, int pickerNameResource) {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType(type);
        picker.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(picker, REQUEST_OPEN_FILE);
        } catch (Exception error) {
            Toast.makeText(this, getString(R.string.attachment_picker_unavailable,
                    getString(pickerNameResource)), Toast.LENGTH_LONG).show();
        }
    }

    private void showTransferDialog() {
        if (transferCard.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) transferCard.getParent()).removeView(transferCard);
        }
        transferCard.setVisibility(View.VISIBLE);
        setTransferExpanded(true);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.transfer_title)
                .setView(transferCard)
                .setNegativeButton("Kapat", null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            if (transferCard.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) transferCard.getParent()).removeView(transferCard);
            }
            if (mainRoot != null && transferCard.getParent() == null) {
                mainRoot.addView(transferCard);
            }
            transferCard.setVisibility(View.GONE);
            setTransferExpanded(false);
        });
        dialog.show();
    }

    private void showNavigationDialog() {
        EditText destination = new EditText(this);
        destination.setHint("Gitmek istediğin yer");
        destination.setTextSize(16);
        destination.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        form.addView(destination);
        new AlertDialog.Builder(this)
                .setTitle("Yol tarifi oluştur")
                .setMessage("Rota, seçtiğin harita uygulamasında açılır. Çip rotayı otomatik başlatmaz.")
                .setView(form)
                .setPositiveButton("Onayla", (dialog, which) -> {
                    String place = destination.getText().toString().trim();
                    if (place.isEmpty()) {
                        Toast.makeText(this, "Gitmek istediğin yeri yaz.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    handleAssistantCommand("yol tarifi " + place);
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showAppPickerDialog() {
        String[] apps = {"Haritalar", "WhatsApp", "Instagram", "Telegram", "YouTube", "Spotify",
                "Gmail", "Chrome", "Kamera"};
        new AlertDialog.Builder(this)
                .setTitle("Uygulama aç")
                .setMessage("Yalnız listelenen uygulamalar denenir. Kurulu olmayan uygulamalar açılamaz; uygulama içindeki işlemi Çip yapmaz.")
                .setItems(apps, (dialog, which) -> {
                    handleAssistantCommand(apps[which] + " uygulamasını aç");
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showSearchDialog() {
        EditText query = new EditText(this);
        query.setHint("Aramak istediğin konu");
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        query.setContentDescription("Web araması için konu");
        LinearLayout form = new LinearLayout(this);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        form.addView(query, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this)
                .setTitle("Web'de ara")
                .setMessage("Arama dış tarayıcıya aktarılır; web sonuçları Çip sohbetine alınmaz.")
                .setView(form)
                .setPositiveButton("Ara", (dialog, which) -> {
                    String text = query.getText().toString().trim();
                    if (!text.isEmpty()) {
                        handleAssistantCommand("webde ara " + text);
                    }
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void showSettings() {
        LinearLayout settingsRoot = new LinearLayout(this);
        settingsRoot.setOrientation(LinearLayout.VERTICAL);
        settingsRoot.setBackgroundColor(getColor(R.color.palette_background));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(22), dp(22), dp(16), dp(20));
        android.graphics.drawable.Drawable headerBackground =
                getDrawable(R.drawable.bg_premium_header).mutate();
        header.setBackground(headerBackground);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, -2);
        headerParams.setMargins(dp(14), dp(14), dp(14), 0);
        settingsRoot.addView(header, headerParams);

        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        TextView eyebrow = new TextView(this);
        eyebrow.setText(R.string.settings_eyebrow);
        eyebrow.setTextSize(10);
        eyebrow.setLetterSpacing(0.16f);
        eyebrow.setTextColor(getColor(R.color.palette_accent));
        eyebrow.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.addView(eyebrow);
        TextView settingsTitle = new TextView(this);
        settingsTitle.setText(R.string.settings_button);
        settingsTitle.setTextSize(28);
        settingsTitle.setTextColor(getColor(R.color.palette_text_header));
        settingsTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.addView(settingsTitle);
        TextView settingsSubtitle = new TextView(this);
        settingsSubtitle.setText(R.string.settings_subtitle);
        settingsSubtitle.setTextSize(13);
        settingsSubtitle.setTextColor(getColor(R.color.palette_text_secondary));
        heading.addView(settingsSubtitle);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));

        Button closeButton = new Button(this);
        closeButton.setText("×");
        closeButton.setTextSize(25);
        closeButton.setContentDescription(getString(R.string.settings_close_content_description));
        styleButton(closeButton, getColor(R.color.palette_primary_soft),
                getColor(R.color.palette_text_header), getColor(R.color.palette_border_warm));
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        closeParams.leftMargin = dp(8);
        header.addView(closeButton, closeParams);

        ScrollView settingsScroll = new ScrollView(this);
        settingsScroll.setFillViewport(false);
        settingsScroll.setClipToPadding(false);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18), dp(18), dp(18), dp(20));
        settingsScroll.addView(form);
        settingsRoot.addView(settingsScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout listeningCard = settingsCard();
        addSettingsSectionHeading(listeningCard, getString(R.string.settings_privacy_eyebrow),
                getString(R.string.settings_privacy_title),
                getString(R.string.settings_privacy_description));
        wakeStatus = new TextView(this);
        wakeStatus.setText(WakeWordService.isRunning()
                ? getString(R.string.settings_wake_active)
                : getString(R.string.wake_status_off));
        wakeStatus.setTextSize(13);
        wakeStatus.setTextColor(getColor(R.color.palette_text_secondary));
        wakeStatus.setPadding(dp(10), dp(8), dp(10), dp(8));
        wakeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        wakeIndicator = new TextView(this);
        wakeIndicator.setText("✦");
        wakeIndicator.setTextSize(16);
        wakeIndicator.setTextColor(WakeWordService.isRunning()
                ? getColor(R.color.palette_success) : getColor(R.color.palette_text_muted));
        wakeIndicator.setGravity(Gravity.CENTER);
        LinearLayout wakeRow = new LinearLayout(this);
        wakeRow.setGravity(Gravity.CENTER_VERTICAL);
        wakeRow.setBackground(roundedBackground(getColor(R.color.palette_surface_raised),
                dp(15), getColor(R.color.palette_border_subtle)));
        wakeRow.addView(wakeIndicator, new LinearLayout.LayoutParams(dp(40), dp(44)));
        wakeRow.addView(wakeStatus, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams wakeRowParams = new LinearLayout.LayoutParams(-1, -2);
        wakeRowParams.topMargin = dp(14);
        listeningCard.addView(wakeRow, wakeRowParams);
        wakeWordButton = new Button(this);
        wakeWordButton.setText(WakeWordService.isRunning()
                ? R.string.wake_button_stop : R.string.wake_button_start);
        styleButton(wakeWordButton, WakeWordService.isRunning()
                        ? getColor(R.color.palette_warning_surface)
                        : getColor(R.color.palette_success_surface),
                WakeWordService.isRunning() ? getColor(R.color.palette_warning)
                        : getColor(R.color.palette_success),
                WakeWordService.isRunning() ? getColor(R.color.palette_border_warning)
                        : getColor(R.color.palette_border_success));
        wakeWordButton.setOnClickListener(view -> toggleWakeWordService());
        wakeWordButton.setContentDescription(getString(R.string.settings_wake_toggle_content_description));
        LinearLayout.LayoutParams wakeButtonParams = new LinearLayout.LayoutParams(-1, -2);
        wakeButtonParams.topMargin = dp(10);
        listeningCard.addView(wakeWordButton, wakeButtonParams);
        TextView wakePrivacyNote = new TextView(this);
        wakePrivacyNote.setText(R.string.wake_privacy_note);
        wakePrivacyNote.setTextSize(12);
        wakePrivacyNote.setTextColor(getColor(R.color.palette_text_muted));
        wakePrivacyNote.setPadding(dp(2), dp(12), dp(2), 0);
        listeningCard.addView(wakePrivacyNote);
        form.addView(listeningCard);

        LinearLayout connectionCard = settingsCard();
        addSettingsSectionHeading(connectionCard, getString(R.string.settings_connection_eyebrow),
                getString(R.string.settings_connection_title),
                getString(R.string.settings_connection_description));
        EditText urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setHint(R.string.settings_server_url_hint);
        urlInput.setContentDescription(getString(R.string.settings_server_url_content_description));
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setText(preferences.getString(KEY_SERVER_URL, ""));
        styleSettingsInput(urlInput);
        addSettingsFieldLabel(connectionCard, getString(R.string.settings_server_url_label));
        connectionCard.addView(urlInput);

        EditText keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setHint(R.string.settings_api_key_hint);
        keyInput.setContentDescription(getString(R.string.settings_api_key_content_description));
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        styleSettingsInput(keyInput);
        String currentApiKey;
        try {
            currentApiKey = readApiKey();
        } catch (IllegalStateException error) {
            currentApiKey = "";
            Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
        }
        keyInput.setText(currentApiKey);
        LinearLayout.LayoutParams keyParams = new LinearLayout.LayoutParams(-1, -2);
        keyParams.topMargin = dp(12);
        connectionCard.addView(fieldLabel(getString(R.string.settings_api_key_label)));
        connectionCard.addView(keyInput, keyParams);
        TextView securityNote = new TextView(this);
        securityNote.setText(R.string.settings_security_note);
        securityNote.setTextSize(12);
        securityNote.setTextColor(getColor(R.color.palette_text_muted));
        securityNote.setPadding(dp(2), dp(12), dp(2), 0);
        connectionCard.addView(securityNote);
        LinearLayout.LayoutParams connectionParams = new LinearLayout.LayoutParams(-1, -2);
        connectionParams.topMargin = dp(14);
        form.addView(connectionCard, connectionParams);

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(18), dp(12), dp(18), dp(14));
        footer.setBackgroundColor(getColor(R.color.palette_surface));
        View footerRule = new View(this);
        footerRule.setBackgroundColor(getColor(R.color.palette_border_subtle));
        settingsRoot.addView(footerRule, new LinearLayout.LayoutParams(-1, dp(1)));
        Button deleteKeyButton = new Button(this);
        deleteKeyButton.setText(R.string.settings_delete_key);
        styleButton(deleteKeyButton, getColor(R.color.palette_danger_surface),
                getColor(R.color.palette_danger), getColor(R.color.palette_border_danger));
        footer.addView(deleteKeyButton, new LinearLayout.LayoutParams(0, -2, 1));
        Button saveButton = new Button(this);
        saveButton.setText(R.string.settings_save);
        styleButton(saveButton, getColor(R.color.palette_primary),
                getColor(R.color.palette_text_header), 0x00FFFFFF);
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(0, -2, 1);
        saveParams.leftMargin = dp(10);
        footer.addView(saveButton, saveParams);
        settingsRoot.addView(footer);

        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.setContentView(settingsRoot);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);
        closeButton.setOnClickListener(view -> dialog.dismiss());
        saveButton.setOnClickListener(view -> {
            String serverUrl = urlInput.getText().toString().trim();
            String apiKey = keyInput.getText().toString().trim();
            Uri uri = Uri.parse(serverUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                urlInput.setError(getString(R.string.settings_invalid_server_url));
                return;
            }
            try {
                if (apiKey.isEmpty() && readApiKey().isEmpty()) {
                    keyInput.setError(getString(R.string.settings_api_key_required));
                    return;
                }
            } catch (IllegalStateException error) {
                keyInput.setError(error.getMessage());
                return;
            }
            try {
                if (!apiKey.isEmpty()) {
                    saveApiKey(apiKey);
                }
                preferences.edit().putString(KEY_SERVER_URL, trimTrailingSlash(serverUrl)).apply();
                dialog.dismiss();
                Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
            } catch (Exception error) {
                Toast.makeText(this, getString(R.string.settings_save_key_failed, error.getMessage()),
                        Toast.LENGTH_LONG).show();
            }
        });
        deleteKeyButton.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle(R.string.settings_delete_key_title)
                .setMessage(R.string.settings_delete_key_message)
                .setPositiveButton(R.string.settings_delete_key_confirm, (confirmDialog, which) -> {
                try {
                    clearApiKey();
                    keyInput.setText("");
                    Toast.makeText(this, R.string.settings_key_deleted, Toast.LENGTH_SHORT).show();
                } catch (Exception error) {
                    Toast.makeText(this, getString(R.string.settings_key_delete_failed, error.getMessage()),
                            Toast.LENGTH_LONG).show();
                }
                })
                .setNegativeButton(R.string.settings_cancel, null)
                .show());
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(-1, -1);
            dialog.getWindow().setStatusBarColor(getColor(R.color.palette_header_start));
            dialog.getWindow().setNavigationBarColor(getColor(R.color.palette_background));
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            dialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private LinearLayout settingsCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(roundedBackground(getColor(R.color.palette_surface), dp(20),
                getColor(R.color.palette_border_subtle)));
        return card;
    }

    private void addSettingsSectionHeading(LinearLayout card, String eyebrow, String title, String detail) {
        TextView label = fieldLabel(eyebrow);
        card.addView(label);
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(19);
        heading.setTextColor(getColor(R.color.palette_text_primary));
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(-1, -2);
        headingParams.topMargin = dp(4);
        card.addView(heading, headingParams);
        TextView description = new TextView(this);
        description.setText(detail);
        description.setTextSize(13);
        description.setTextColor(getColor(R.color.palette_text_secondary));
        LinearLayout.LayoutParams descriptionParams = new LinearLayout.LayoutParams(-1, -2);
        descriptionParams.topMargin = dp(4);
        card.addView(description, descriptionParams);
    }

    private TextView fieldLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(10);
        label.setLetterSpacing(0.13f);
        label.setTextColor(getColor(R.color.palette_accent));
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        return label;
    }

    private void addSettingsFieldLabel(LinearLayout card, String text) {
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
        labelParams.topMargin = dp(16);
        card.addView(fieldLabel(text), labelParams);
    }

    private void styleSettingsInput(EditText input) {
        input.setTextColor(getColor(R.color.palette_text_primary));
        input.setHintTextColor(getColor(R.color.palette_text_muted));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setBackground(roundedBackground(getColor(R.color.palette_surface_input), dp(14),
                getColor(R.color.palette_border)));
    }

    private void showTransferPairingDialog() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            showTransferError(new IllegalStateException(
                    "Güvenli aktarım biyometrik imza için Android 9 veya üzerini gerektirir."));
            return;
        }
        EditText codeInput = new EditText(this);
        codeInput.setSingleLine(true);
        codeInput.setHint("Bilgisayardaki 10 haneli eşleşme kodu");
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout form = new LinearLayout(this);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        form.addView(codeInput, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Bilgisayarı eşleştir")
                .setMessage("Eşleşme kodunu yalnızca güvendiğin bilgisayarda oluştur.")
                .setView(form)
                .setPositiveButton("Eşleştir", null)
                .setNegativeButton("İptal", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String code = codeInput.getText().toString().trim();
                    if (!code.matches("[0-9]{10}")) {
                        codeInput.setError("10 haneli sayısal kodu gir.");
                        return;
                    }
                    dialog.dismiss();
                    confirmTransferPairReplacement(code);
                }));
        dialog.show();
    }

    private void confirmTransferPairReplacement(String pairingCode) {
        TransferCredentials oldCredentials;
        try {
            oldCredentials = transferCredentialStore.read();
        } catch (IllegalStateException error) {
            showTransferError(error);
            return;
        }
        if (oldCredentials == null) {
            claimTransferPairing(pairingCode, null);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Eşleşmeyi değiştir?")
                .setMessage("Mevcut bilgisayar eşleşmesi kaldırılacak ve yeni kodla eşleşilecek.")
                .setPositiveButton("Devam et", (dialog, which) -> claimTransferPairing(pairingCode, oldCredentials))
                .setNegativeButton("İptal", null)
                .show();
    }

    private void claimTransferPairing(String pairingCode, TransferCredentials oldCredentials) {
        String serverUrl = trimTrailingSlash(preferences.getString(KEY_SERVER_URL, ""));
        if (serverUrl.isEmpty()) {
            showSettings();
            return;
        }
        updateTransferStatus("Bilgisayar eşleştiriliyor...");
        network.execute(() -> {
            try {
                if (oldCredentials != null) {
                    new TransferApi(oldCredentials.serverUrl).revoke(oldCredentials);
                    transferCredentialStore.clear();
                }
                AndroidBiometricApproval signer = (AndroidBiometricApproval) transferApproval;
                TransferApi.PairingResult result =
                        new TransferApi(serverUrl).claim(pairingCode, signer.publicKeyPem());
                transferCredentialStore.save(serverUrl, result.pairingId, result.deviceToken);
                runOnUiThread(() -> {
                    long days = Math.max(1L, result.expiresInSeconds / 86_400L);
                    updateTransferStatus("Bilgisayar eşleşti. Eşleşme süresi: yaklaşık " + days + " gün.");
                    pollTransferActions(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> showTransferError(error));
            }
        });
    }

    private void revokeTransferPairing() {
        TransferCredentials credentials;
        try {
            credentials = transferCredentialStore.read();
        } catch (IllegalStateException error) {
            showTransferError(error);
            return;
        }
        if (credentials == null) {
            updateTransferStatus("Kaldırılacak eşleşme yok.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Eşleşmeyi kaldır?")
                .setMessage("Bu cihazın bilgisayarla dosya aktarım yetkisi iptal edilecek.")
                .setPositiveButton("Kaldır", (dialog, which) -> network.execute(() -> {
                    try {
                        new TransferApi(credentials.serverUrl).revoke(credentials);
                        transferCredentialStore.clear();
                        runOnUiThread(() -> {
                            transferActionsContainer.removeAllViews();
                            updateTransferStatus("Bilgisayar eşleşmesi kaldırıldı.");
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> showTransferError(error));
                    }
                }))
                .setNegativeButton("İptal", null)
                .show();
    }

    private void pollTransferActions(boolean showStatus) {
        if (transferPollInProgress) {
            return;
        }
        TransferCredentials credentials;
        try {
            credentials = transferCredentialStore.read();
        } catch (IllegalStateException error) {
            showTransferError(error);
            return;
        }
        if (credentials == null) {
            transferActionsContainer.removeAllViews();
            updateTransferStatus("Bilgisayar eşleşmesi yok.");
            return;
        }
        String configuredServer = trimTrailingSlash(preferences.getString(KEY_SERVER_URL, ""));
        if (!credentials.serverUrl.equals(configuredServer)) {
            updateTransferStatus("Eşleşme başka bir sunucuya kayıtlı. Eski eşleşmeyi kaldırıp yeniden eşleştir.");
            return;
        }
        transferPollInProgress = true;
        if (showStatus) {
            updateTransferStatus("Aktarım istekleri denetleniyor...");
        }
        network.execute(() -> {
            try {
                List<TransferAction> actions =
                        new TransferApi(credentials.serverUrl).listActions(credentials);
                runOnUiThread(() -> renderTransferActions(actions));
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (showStatus) {
                        showTransferError(error);
                    } else {
                        updateTransferStatus(error.getMessage() == null
                                ? "Aktarım istekleri denetlenemedi." : error.getMessage());
                    }
                });
            } finally {
                runOnUiThread(() -> transferPollInProgress = false);
            }
        });
    }

    private void renderTransferActions(List<TransferAction> actions) {
        transferActionsContainer.removeAllViews();
        updateTransferStatus(actions.isEmpty()
                ? "Eşleşme etkin; bekleyen aktarım isteği yok."
                : actions.size() + " aktarım isteği.");
        for (TransferAction action : actions) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(10), dp(8), dp(10), dp(6));
            card.setBackground(roundedBackground(getColor(R.color.palette_surface_raised),
                    dp(18), getColor(R.color.palette_border)));
            TextView detail = new TextView(this);
            String direction = action.direction.equals("pc_to_phone")
                    ? "Bilgisayardan telefona" : "Telefondan bilgisayara";
            detail.setText(getString(R.string.transfer_action_details, direction, action.filename,
                    formatFileSize(action.size), transferStateLabel(action.state)));
            detail.setTextColor(getColor(R.color.palette_text_secondary));
            detail.setTextSize(13);
            card.addView(detail);
            LinearLayout controls = new LinearLayout(this);
            controls.setGravity(Gravity.END);
            if (action.awaitsApproval() && action.direction.equals("pc_to_phone")) {
                Button download = new Button(this);
                download.setText(R.string.transfer_action_review);
                styleButton(download, getColor(R.color.palette_primary),
                        getColor(R.color.palette_text_header), 0x00FFFFFF);
                download.setOnClickListener(view -> confirmDownloadAction(action));
                controls.addView(download);
            } else if (action.direction.equals("pc_to_phone") && action.state.equals("ready")) {
                Button download = new Button(this);
                download.setText(R.string.transfer_action_download);
                styleButton(download, getColor(R.color.palette_success_surface),
                        getColor(R.color.palette_success), getColor(R.color.palette_border_success));
                download.setOnClickListener(view -> downloadReadyAction(action));
                controls.addView(download);
            } else if (action.direction.equals("phone_to_pc")
                    && (action.awaitsApproval() || action.state.equals("approved")
                    || action.state.equals("receiving"))) {
                Button upload = new Button(this);
                upload.setText(action.awaitsApproval() ? "Dosyayı seç ve onayla" : "Yüklemeyi sürdür");
                styleButton(upload, getColor(R.color.palette_surface_input),
                        getColor(R.color.palette_text_secondary), getColor(R.color.palette_border));
                upload.setOnClickListener(view -> startPhoneUploadPicker(action));
                controls.addView(upload);
            }
            if (!action.state.equals("completed") && !action.state.equals("cancelled")) {
                Button cancel = new Button(this);
                cancel.setText(R.string.transfer_action_cancel);
                styleButton(cancel, getColor(R.color.palette_danger_surface),
                        getColor(R.color.palette_danger), getColor(R.color.palette_border_danger));
                cancel.setOnClickListener(view -> confirmCancelTransfer(action));
                controls.addView(cancel);
            }
            card.addView(controls);
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.bottomMargin = dp(6);
            transferActionsContainer.addView(card, cardParams);
        }
    }

    private void confirmDownloadAction(TransferAction action) {
        if (!action.awaitsApproval() || !"pc_to_phone".equals(action.direction)) {
            showTransferError(new IllegalStateException("Bu aktarım isteği onay beklemiyor."));
            return;
        }
        String prompt = "Bilgisayardan telefona dosya alınacak.\n\nDosya: " + action.filename
                + "\nBoyut: " + formatFileSize(action.size)
                + "\nSHA-256: " + action.sha256
                + "\n\nDevam etmeden önce Android biyometrik onayı gerekecek.";
        new AlertDialog.Builder(this)
                .setTitle("Dosya aktarımını incele")
                .setMessage(prompt)
                .setPositiveButton("Biyometrik onayla", (dialog, which) -> approveAndDownload(action))
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    private void startPhoneUploadPicker(TransferAction existingAction) {
        if (transferUploadBusy) {
            updateTransferStatus("Başka bir dosya aktarımı zaten sürüyor.");
            return;
        }
        if (transferUploadFile != null && transferUploadFile.exists()
                && !transferUploadFile.delete()) {
            showTransferError(new IOException("Önceki geçici dosya silinemedi."));
            return;
        }
        transferUploadBusy = true;
        transferActionAwaitingUpload = existingAction;
        transferUploadFile = null;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        try {
            startActivityForResult(picker, REQUEST_TRANSFER_UPLOAD);
        } catch (Exception error) {
            transferUploadBusy = false;
            transferActionAwaitingUpload = null;
            showTransferError(error);
        }
    }

    private void preparePhoneUpload(Uri sourceUri) {
        if (sourceUri == null) {
            transferUploadBusy = false;
            transferActionAwaitingUpload = null;
            return;
        }
        final TransferAction existing = transferActionAwaitingUpload;
        final String filename;
        try {
            filename = transferBasename(sourceUri);
        } catch (Exception error) {
            transferUploadBusy = false;
            transferActionAwaitingUpload = null;
            showTransferError(error);
            return;
        }
        File selectedBytes = new File(getCacheDir(), "cip-transfer-upload-" + UUID.randomUUID() + ".part");
        updateTransferStatus("Seçilen dosya güvenli biçimde hazırlanıyor...");
        network.execute(() -> {
            try {
                copyTransferSource(sourceUri, selectedBytes);
                long size = selectedBytes.length();
                if (size < 1) {
                    throw new IOException("Boş dosyalar aktarılamaz.");
                }
                String sha256 = TransferApi.sha256(selectedBytes);
                if (existing != null && (!filename.equals(existing.filename)
                        || size != existing.size || !sha256.equals(existing.sha256))) {
                    throw new IOException("Seçilen dosyanın adı, boyutu veya SHA-256 özeti aktarım isteğiyle eşleşmiyor.");
                }
                if (existing != null) {
                    runOnUiThread(() -> {
                        transferUploadFile = selectedBytes;
                        if (existing.awaitsApproval()) {
                            confirmUploadAction(existing, selectedBytes);
                        } else {
                            uploadPreviouslyApprovedAction(existing, selectedBytes);
                        }
                    });
                    return;
                }
                TransferCredentials credentials = requireCurrentTransferCredentials(null);
                TransferAction action = new TransferApi(credentials.serverUrl)
                        .createPhoneUploadAction(credentials, filename, size, sha256);
                runOnUiThread(() -> {
                    transferActionAwaitingUpload = action;
                    transferUploadFile = selectedBytes;
                    confirmUploadAction(action, selectedBytes);
                });
            } catch (Exception error) {
                if (selectedBytes.exists() && !selectedBytes.delete()) {
                    error.addSuppressed(new IOException("Geçici dosya silinemedi."));
                }
                runOnUiThread(() -> {
                    transferUploadBusy = false;
                    transferActionAwaitingUpload = null;
                    showTransferError(error);
                });
            }
        });
    }

    private String transferBasename(Uri uri) throws Exception {
        String displayName = selectedFileName(uri);
        if (displayName == null || displayName.trim().isEmpty()) {
            throw new IOException("Seçilen dosyanın adı okunamadı.");
        }
        String basename = displayName.replace('\\', '/');
        int separator = basename.lastIndexOf('/');
        if (separator >= 0) {
            basename = basename.substring(separator + 1);
        }
        if (basename.trim().isEmpty() || basename.equals(".") || basename.equals("..")
                || basename.length() > 255 || containsControlCharacter(basename)) {
            throw new IOException("Seçilen dosyanın adı geçersiz.");
        }
        return basename;
    }

    private boolean containsControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private void copyTransferSource(Uri source, File destination) throws Exception {
        long copied = 0;
        try (InputStream input = getContentResolver().openInputStream(source);
             OutputStream output = new FileOutputStream(destination)) {
            if (input == null) {
                throw new IOException("Seçilen dosya okunamadı.");
            }
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                copied += count;
                if (copied > TransferAction.MAX_FILE_SIZE) {
                    throw new IOException("Dosyalar en fazla 20 MiB olabilir.");
                }
                output.write(buffer, 0, count);
            }
            output.flush();
        } catch (Exception error) {
            if (destination.exists() && !destination.delete()) {
                error.addSuppressed(new IOException("Geçici dosya silinemedi."));
            }
            throw error;
        }
    }

    private void confirmUploadAction(TransferAction action, File selectedBytes) {
        if (!action.awaitsApproval() || !"phone_to_pc".equals(action.direction)) {
            transferUploadBusy = false;
            showTransferError(new IllegalStateException("Bu aktarım isteği biyometrik onay beklemiyor."));
            return;
        }
        String prompt = "Seçilen dosya bilgisayara gönderilecek.\n\nDosya: " + action.filename
                + "\nBoyut: " + formatFileSize(action.size)
                + "\nSHA-256: " + action.sha256
                + "\n\nGönderimden önce bu işlem için biyometrik onay gerekecek.";
        new AlertDialog.Builder(this)
                .setTitle("Dosya aktarımını incele")
                .setMessage(prompt)
                .setPositiveButton("Biyometrik onayla", (dialog, which) ->
                        approveAndUpload(action, selectedBytes))
                .setNegativeButton("Vazgeç", (dialog, which) -> deletePendingTransferUpload())
                .show();
    }

    private void approveAndUpload(TransferAction action, File source) {
        transferApproval.signChallenge(this, action.challenge, (signature, error) -> {
            if (signature == null) {
                transferUploadBusy = false;
                showTransferError(new IllegalStateException(error == null
                        ? "Biyometrik onay tamamlanamadı." : error));
                return;
            }
            final TransferCredentials credentials;
            try {
                credentials = requireCurrentTransferCredentials(action.pairingId);
            } catch (Exception credentialError) {
                transferUploadBusy = false;
                showTransferError(credentialError);
                return;
            }
            updateTransferStatus("Biyometrik onay gönderiliyor...");
            network.execute(() -> {
                try {
                    TransferApi api = new TransferApi(credentials.serverUrl);
                    api.approve(credentials, action, signature);
                    updateTransferStatusFromWorker("Onaylandı; dosya bilgisayara yükleniyor...");
                    api.upload(credentials, action, source);
                    runOnUiThread(() -> {
                        transferUploadBusy = false;
                        deletePendingTransferUpload();
                        updateTransferStatus("Dosya bilgisayara hazırlandı.");
                        pollTransferActions(true);
                    });
                } catch (Exception transferError) {
                    runOnUiThread(() -> {
                        transferUploadBusy = false;
                        showTransferError(transferError);
                        pollTransferActions(false);
                    });
                }
            });
        });
    }

    private void uploadPreviouslyApprovedAction(TransferAction action, File source) {
        if (!action.state.equals("approved") && !action.state.equals("receiving")) {
            transferUploadBusy = false;
            showTransferError(new IllegalStateException("Aktarım sunucuda gönderim için onaylanmamış."));
            return;
        }
        final TransferCredentials credentials;
        try {
            credentials = requireCurrentTransferCredentials(action.pairingId);
        } catch (Exception error) {
            transferUploadBusy = false;
            showTransferError(error);
            return;
        }
        updateTransferStatus("Onaylanmış dosya bilgisayara yükleniyor...");
        network.execute(() -> {
            try {
                new TransferApi(credentials.serverUrl).upload(credentials, action, source);
                runOnUiThread(() -> {
                    transferUploadBusy = false;
                    deletePendingTransferUpload();
                    updateTransferStatus("Dosya bilgisayara hazırlandı.");
                    pollTransferActions(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    transferUploadBusy = false;
                    showTransferError(error);
                    pollTransferActions(false);
                });
            }
        });
    }

    private TransferCredentials requireCurrentTransferCredentials(String expectedPairingId) throws IOException {
        TransferCredentials credentials = transferCredentialStore.read();
        String configuredServer = trimTrailingSlash(preferences.getString(KEY_SERVER_URL, ""));
        if (credentials == null || !credentials.serverUrl.equals(configuredServer)) {
            throw new IOException("Geçerli bilgisayar eşleşmesi yok veya sunucu değişmiş.");
        }
        if (expectedPairingId != null && !credentials.pairingId.equals(expectedPairingId)) {
            throw new IOException("Aktarım isteği bu eşleşmeye ait değil.");
        }
        return credentials;
    }

    private void deletePendingTransferUpload() {
        if (transferUploadFile != null && transferUploadFile.exists()
                && !transferUploadFile.delete()) {
            Toast.makeText(this, "Geçici aktarım dosyası silinemedi.", Toast.LENGTH_LONG).show();
        }
        transferUploadFile = null;
        transferActionAwaitingUpload = null;
        transferUploadBusy = false;
    }

    private void updateTransferStatusFromWorker(String status) {
        runOnUiThread(() -> updateTransferStatus(status));
    }

    private void approveAndDownload(TransferAction action) {
        if (!action.awaitsApproval() || action.challenge == null) {
            showTransferError(new IllegalStateException("Geçerli aktarım onay bilgisi yok."));
            return;
        }
        updateTransferStatus("Biyometrik onay bekleniyor...");
        transferApproval.signChallenge(this, action.challenge, (signature, error) -> {
            if (signature == null) {
                showTransferError(new IllegalStateException(error == null
                        ? "Biyometrik onay tamamlanamadı." : error));
                return;
            }
            TransferCredentials credentials;
            try {
                credentials = transferCredentialStore.read();
            } catch (IllegalStateException credentialError) {
                showTransferError(credentialError);
                return;
            }
            if (credentials == null || !credentials.pairingId.equals(action.pairingId)
                    || !credentials.serverUrl.equals(trimTrailingSlash(
                    preferences.getString(KEY_SERVER_URL, "")))) {
                showTransferError(new IllegalStateException("Aktarım eşleşmesi artık geçerli değil."));
                return;
            }
            updateTransferStatus("İstek imzalanıyor ve dosya doğrulanıyor...");
            network.execute(() -> {
                try {
                    TransferApi api = new TransferApi(credentials.serverUrl);
                    api.approve(credentials, action, signature);
                    List<TransferAction> actions = api.listActions(credentials);
                    TransferAction latest = findTransferAction(actions, action.actionId);
                    if (latest == null || !"ready".equals(latest.state)) {
                        runOnUiThread(() -> {
                            renderTransferActions(actions);
                            updateTransferStatus("Onaylandı. Bilgisayar dosyayı hazırladığında indirebilirsin.");
                        });
                        return;
                    }
                    downloadTransferFile(api, credentials, latest);
                } catch (Exception transferError) {
                    runOnUiThread(() -> {
                        showTransferError(transferError);
                        pollTransferActions(false);
                    });
                }
            });
        });
    }

    private void downloadReadyAction(TransferAction action) {
        if (!"pc_to_phone".equals(action.direction) || !"ready".equals(action.state)) {
            showTransferError(new IllegalStateException("Dosya indirmeye hazır değil."));
            return;
        }
        final TransferCredentials credentials;
        try {
            credentials = requireCurrentTransferCredentials(action.pairingId);
        } catch (Exception error) {
            showTransferError(error);
            return;
        }
        updateTransferStatus("Hazır dosya indiriliyor ve doğrulanıyor...");
        network.execute(() -> {
            try {
                downloadTransferFile(new TransferApi(credentials.serverUrl), credentials, action);
            } catch (Exception error) {
                runOnUiThread(() -> {
                    showTransferError(error);
                    pollTransferActions(false);
                });
            }
        });
    }

    private void downloadTransferFile(TransferApi api, TransferCredentials credentials,
                                      TransferAction action) throws Exception {
        File downloaded = new File(getCacheDir(), "cip-transfer-" + UUID.randomUUID() + ".part");
        try {
            api.download(credentials, action, downloaded);
            runOnUiThread(() -> requestDownloadDestination(action, downloaded));
        } catch (Exception error) {
            if (downloaded.exists() && !downloaded.delete()) {
                error.addSuppressed(new IOException("Geçici aktarım dosyası silinemedi."));
            }
            throw error;
        }
    }

    private TransferAction findTransferAction(List<TransferAction> actions, String actionId) {
        for (TransferAction action : actions) {
            if (action.actionId.equals(actionId)) {
                return action;
            }
        }
        return null;
    }

    private void requestDownloadDestination(TransferAction action, File downloaded) {
        transferActionAwaitingSave = action;
        transferDownloadFile = downloaded;
        transferStatus.setOnClickListener(null);
        Intent createDocument = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        createDocument.addCategory(Intent.CATEGORY_OPENABLE);
        createDocument.setType("application/octet-stream");
        createDocument.putExtra(Intent.EXTRA_TITLE, safeTransferFilename(action.filename));
        try {
            startActivityForResult(createDocument, REQUEST_TRANSFER_SAVE);
            updateTransferStatus("Dosya doğrulandı. Kaydedilecek konumu seç.");
        } catch (Exception error) {
            deletePendingTransferDownload();
            showTransferError(error);
        }
    }

    private void confirmCancelTransfer(TransferAction action) {
        new AlertDialog.Builder(this)
                .setTitle("Aktarımı iptal et?")
                .setMessage(action.filename + " aktarım isteği iptal edilecek.")
                .setPositiveButton("İptal et", (dialog, which) -> {
                    TransferCredentials credentials;
                    try {
                        credentials = transferCredentialStore.read();
                    } catch (IllegalStateException error) {
                        showTransferError(error);
                        return;
                    }
                    if (credentials == null || !credentials.pairingId.equals(action.pairingId)) {
                        showTransferError(new IllegalStateException("Aktarım eşleşmesi artık geçerli değil."));
                        return;
                    }
                    network.execute(() -> {
                        try {
                            new TransferApi(credentials.serverUrl).cancel(credentials, action);
                            runOnUiThread(() -> pollTransferActions(true));
                        } catch (Exception error) {
                            runOnUiThread(() -> showTransferError(error));
                        }
                    });
                })
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    private void copyVerifiedDownload(Uri destination) throws Exception {
        if (destination == null || transferDownloadFile == null || transferActionAwaitingSave == null) {
            throw new IllegalStateException("Kaydedilecek doğrulanmış aktarım dosyası yok.");
        }
        if (!TransferApi.sha256(transferDownloadFile).equals(transferActionAwaitingSave.sha256)
                || transferDownloadFile.length() != transferActionAwaitingSave.size) {
            throw new IOException("Kaydetmeden önce aktarım dosyasının doğrulaması başarısız oldu.");
        }
        try (InputStream input = new FileInputStream(transferDownloadFile);
             OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
            if (output == null) {
                throw new IOException("Seçilen konumda dosya oluşturulamadı.");
            }
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.flush();
        }
    }

    private void deletePendingTransferDownload() {
        if (transferDownloadFile != null && transferDownloadFile.exists()
                && !transferDownloadFile.delete()) {
            Toast.makeText(this, "Geçici aktarım dosyası silinemedi.", Toast.LENGTH_LONG).show();
        }
        transferDownloadFile = null;
        transferActionAwaitingSave = null;
    }

    private void updateTransferStatus(String status) {
        if (transferStatus != null) {
            transferStatus.setText(status);
            transferStatus.setTextColor(getColor(R.color.palette_text_secondary));
            transferStatus.setOnClickListener(null);
        }
    }

    private void showTransferError(Exception error) {
        String message = error.getMessage() == null ? "Aktarım işlemi başarısız oldu." : error.getMessage();
        updateTransferStatus(message);
        if (transferStatus != null) {
            transferStatus.setTextColor(getColor(R.color.palette_danger));
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String transferStateLabel(String state) {
        switch (state) {
            case "awaiting_approval": return "Biyometrik onay bekliyor";
            case "approved": return "Onaylandı";
            case "receiving": return "Alınıyor";
            case "ready": return "Hazır";
            case "sending": return "Gönderiliyor";
            case "completed": return "Tamamlandı";
            case "cancelled": return "İptal edildi";
            default: return state;
        }
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " bayt";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private String safeTransferFilename(String filename) {
        String safe = filename.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) {
            return "cip-transfer.bin";
        }
        if (safe.length() > 200) {
            safe = safe.substring(0, 200);
        }
        return safe;
    }

    private void sendText() {
        sendText(messageInput.getText().toString().trim());
    }

    private void sendText(String text) {
        text = text.trim();
        if (text.isEmpty()) {
            return;
        }
        String localAnswer = DeviceTimeAnswerer.answer(text);
        if (localAnswer != null) {
            messageInput.setText("");
            renderMessage("Sen", text);
            conversationHistory.addTurn(text, localAnswer);
            pauseWakeWordService();
            showAnswer(localAnswer);
            return;
        }
        DeviceCommandRouter.Result localAction = DeviceCommandRouter.route(text);
        if (localAction != null) {
            messageInput.setText("");
            renderMessage("Sen", text);
            launchDeviceAction(localAction.action, localAction.phoneNumber, localAction.payload);
            return;
        }
        if (!ensureConfigured()) {
            resumeWakeWordServiceIfActive();
            return;
        }
        messageInput.setText("");
        final String history = conversationHistory.toJson();
        renderMessage("Sen", text);
        pauseWakeWordService();
        setBusy(true);
        final String command = text;
        network.execute(() -> {
            try {
                String answer = postForm(
                        "/komut", "text", command, "session", sessionId(), "gecmis", history);
                runOnUiThread(() -> {
                    conversationHistory.addTurn(command, answer);
                    showAnswer(answer);
                });
            } catch (Exception error) {
                runOnUiThread(() -> showError(error));
            } finally {
                runOnUiThread(() -> setBusy(false));
            }
        });
    }

    private void toggleRecording() {
        if (recording) {
            finishRecording();
            return;
        }
        if (!ensureConfigured()) {
            return;
        }
        pauseWakeWordService();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MICROPHONE);
            return;
        }
        startRecording();
    }

    private void toggleWakeWordService() {
        if (WakeWordService.isRunning()) {
            sendWakeServiceAction(WakeWordService.ACTION_STOP, false);
            updateWakeStatus("Sürekli dinleme kapatıldı.");
            return;
        }
        startWakeWordAfterPermissions();
    }

    private void startWakeWordAfterPermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_WAKE_MICROPHONE);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            return;
        }
        Intent service = new Intent(this, WakeWordService.class).setAction(WakeWordService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service);
            } else {
                startService(service);
            }
            updateWakeStatus("Cihaz-üstü dinleme başlatılıyor...");
        } catch (RuntimeException error) {
            updateWakeStatus("Dinleme başlatılamadı: " + error.getMessage());
        }
    }

    private void sendWakeServiceAction(String action, boolean starting) {
        Intent service = new Intent(this, WakeWordService.class).setAction(action);
        try {
            if (starting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service);
            } else {
                startService(service);
            }
        } catch (RuntimeException error) {
            updateWakeStatus("Dinleme durumu değiştirilemedi: " + error.getMessage());
        }
    }

    private void pauseWakeWordService() {
        if (WakeWordService.isRunning()) {
            sendWakeServiceAction(WakeWordService.ACTION_PAUSE, false);
        }
    }

    private void resumeWakeWordServiceIfActive() {
        if (WakeWordService.isRunning()) {
            sendWakeServiceAction(WakeWordService.ACTION_RESUME, false);
        }
    }

    private void updateWakeStatus(String status) {
        if (wakeStatus != null) {
            wakeStatus.setText(status == null ? "Dinleme durumu bilinmiyor." : status);
        }
        boolean active = WakeWordService.isRunning();
        if (wakeIndicator != null) {
            wakeIndicator.setTextColor(active ? getColor(R.color.palette_success)
                    : status != null && (status.contains("başlat") || status.contains("algılandı"))
                    ? getColor(R.color.palette_warning) : getColor(R.color.palette_text_muted));
        }
        if (wakeWordButton != null) {
            wakeWordButton.setText(active ? R.string.wake_button_stop : R.string.wake_button_start);
            styleButton(wakeWordButton,
                    active ? getColor(R.color.palette_warning_surface)
                            : getColor(R.color.palette_success_surface),
                    active ? getColor(R.color.palette_warning) : getColor(R.color.palette_success),
                    active ? getColor(R.color.palette_border_warning)
                            : getColor(R.color.palette_border_success));
        }
    }

    private void showWakeCommandStarted(String command) {
        if (command != null && !command.trim().isEmpty()) {
            renderMessage("Sen", command);
        }
        setBusy(true);
    }

    private void showWakeCommandResult(String command, String answer) {
        if (answer != null && !answer.isEmpty()) {
            if (answer.startsWith("Şu an yanıt oluşturamadım.")
                    || answer.startsWith("İstek tamamlanamadı.")) {
                renderMessage("Hata", answer);
            } else {
                renderMessage("Çip", answer);
            }
        }
        setBusy(false);
    }

    private void handleAssistantCommand(String command) {
        DeviceCommandRouter.Result result = DeviceCommandRouter.route(command);
        if (result != null) {
            renderMessage("Sen", command);
            pauseWakeWordService();
            executeDeviceAction(result);
            return;
        }
        sendText(command);
    }

    private void executeDeviceAction(DeviceCommandRouter.Result action) {
        switch (action.action) {
            case CALL_CONTACT:
            case SMS_CONTACT:
            case SEND_LOCATION_TO_CONTACT:
                if (action.phoneNumber != null) {
                    if (action.action == DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT) {
                        beginLocationShare(action);
                    } else if (action.action == DeviceCommandRouter.Action.CALL_CONTACT) {
                        launchDeviceAction(DeviceCommandRouter.Action.DIAL_NUMBER, action.phoneNumber, null);
                    } else {
                        launchDeviceAction(DeviceCommandRouter.Action.COMPOSE_SMS,
                                action.phoneNumber, action.payload);
                    }
                    return;
                }
                if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
                    requestDevicePermission(action, REQUEST_DEVICE_CONTACTS,
                            new String[]{Manifest.permission.READ_CONTACTS}, "Kişilere erişim");
                    return;
                }
                resolveAndExecuteContactAction(action);
                return;
            case SHARE_LOCATION:
                beginLocationShare(action);
                return;
            default:
                launchDeviceAction(action.action, action.phoneNumber, action.payload);
        }
    }

    private void resolveAndExecuteContactAction(DeviceCommandRouter.Result action) {
        List<ContactPhone> matches;
        try {
            matches = findContactPhones(action.recipient);
        } catch (Exception error) {
            Log.e("Cip", "Unable to search the requested contact.", error);
            addMessage("Hata", "Kişi aranamadı. Kişiler iznini ve kişi adını kontrol et.");
            resumeWakeWordServiceIfActive();
            return;
        }
        if (matches.isEmpty()) {
            addMessage("Hata", "Bu adla telefon numarası bulamadım. Kişinin kayıtlı adını söyleyebilir misin?");
            resumeWakeWordServiceIfActive();
        } else if (matches.size() == 1) {
            executeContactAction(action, matches.get(0));
        } else {
            String[] options = new String[matches.size()];
            for (int i = 0; i < matches.size(); i++) {
                ContactPhone contact = matches.get(i);
                options[i] = contact.name + " — " + contact.number;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Hangi kişiyi kullanayım?")
                    .setItems(options, (dialog, index) -> executeContactAction(action, matches.get(index)))
                    .setNegativeButton("İptal", (dialog, which) -> {
                        addMessage("Çip", "İşlem iptal edildi; arama veya mesaj yapılmadı.");
                        resumeWakeWordServiceIfActive();
                    })
                    .show();
        }
    }

    private List<ContactPhone> findContactPhones(String requestedName) {
        LinkedHashMap<String, ContactPhone> contacts = new LinkedHashMap<>();
        for (String query : DeviceActionExecutor.contactSearchNames(requestedName)) {
            Uri lookup = Uri.withAppendedPath(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, query);
            try (Cursor cursor = getContentResolver().query(
                    lookup,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC")) {
                if (cursor != null) {
                    while (cursor.moveToNext() && contacts.size() < 20) {
                        String name = cursor.getString(0);
                        String number = cursor.getString(1);
                        if (name == null || number == null || number.trim().isEmpty()
                                || !DeviceActionExecutor.matchesContact(requestedName, name)) {
                            continue;
                        }
                        contacts.putIfAbsent(number, new ContactPhone(name, number));
                    }
                }
            }
            if (contacts.size() >= 20) {
                break;
            }
        }
        return new ArrayList<>(contacts.values());
    }

    private void executeContactAction(DeviceCommandRouter.Result action, ContactPhone contact) {
        DeviceCommandRouter.Result resolved = new DeviceCommandRouter.Result(
                action.action, contact.number, action.recipient, action.payload);
        executeDeviceAction(resolved);
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestDevicePermission(DeviceCommandRouter.Result action, int requestCode,
                                         String[] permissions, String permissionLabel) {
        for (String permission : permissions) {
            String askedKey = "permission_asked_" + permission;
            boolean previouslyAsked = preferences.getBoolean(askedKey, false);
            if (previouslyAsked && !shouldShowRequestPermissionRationale(permission)) {
                pendingDeviceAction = null;
                addMessage("Hata", permissionLabel
                        + " izni kapalı. İşlem yapılmadı; izni Android uygulama ayarlarından açabilirsin.");
                showAppPermissionSettings(permissionLabel);
                resumeWakeWordServiceIfActive();
                return;
            }
        }
        pendingDeviceAction = action;
        for (String permission : permissions) {
            preferences.edit().putBoolean("permission_asked_" + permission, true).apply();
        }
        addMessage("Çip", "Android " + permissionLabel
                + " izni istendi. İzin verilmeden işlem yapılmayacak.");
        requestPermissions(permissions, requestCode);
    }

    private void showAppPermissionSettings(String permissionLabel) {
        new AlertDialog.Builder(this)
                .setTitle("İzin gerekli")
                .setMessage(permissionLabel + " izni uygulama ayarlarından açılabilir.")
                .setPositiveButton("Ayarları aç", (dialog, which) -> {
                    Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    startActivityForResult(settings, REQUEST_NATIVE_ACTIVITY);
                })
                .setNegativeButton("Kapat", null)
                .show();
    }

    private static final class ContactPhone {
        final String name;
        final String number;

        ContactPhone(String name, String number) {
            this.name = name;
            this.number = number;
        }
    }

    private void sendDirectSms(String phoneNumber, String message) {
        if (!hasPermission(Manifest.permission.SEND_SMS)) {
            DeviceCommandRouter.Result pending = new DeviceCommandRouter.Result(
                    DeviceCommandRouter.Action.COMPOSE_SMS, phoneNumber, null, message);
            requestDevicePermission(pending, REQUEST_DEVICE_SMS,
                    new String[]{Manifest.permission.SEND_SMS}, "SMS gönderimi");
            return;
        }
        SmsManager smsManager = SmsManager.getDefault();
        ArrayList<String> parts = smsManager.divideMessage(message);
        if (parts.size() > 1) {
            smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null);
        } else {
            smsManager.sendTextMessage(phoneNumber, null, message, null, null);
        }
        addMessage("Çip", "SMS gönderim isteği telefona iletildi; mesajın teslim edildiğini doğrulayamıyorum.");
        resumeWakeWordServiceIfActive();
    }

    private void beginLocationShare(DeviceCommandRouter.Result action) {
        if (action.action == DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT
                && action.phoneNumber == null) {
            if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
                requestDevicePermission(action, REQUEST_DEVICE_CONTACTS,
                        new String[]{Manifest.permission.READ_CONTACTS}, "Kişilere erişim");
                return;
            }
            resolveAndExecuteContactAction(action);
            return;
        }
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestDevicePermission(action, REQUEST_DEVICE_LOCATION,
                    new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    }, "konum paylaşımı");
            return;
        }
        if (action.action == DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT
                && !hasPermission(Manifest.permission.SEND_SMS)) {
            requestDevicePermission(action, REQUEST_DEVICE_SMS,
                    new String[]{Manifest.permission.SEND_SMS}, "konum bağlantısını SMS ile gönderme");
            return;
        }

        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (locationManager == null) {
            addMessage("Hata", "Bu cihazda konum hizmeti kullanılamıyor.");
            resumeWakeWordServiceIfActive();
            return;
        }
        String provider;
        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                provider = LocationManager.GPS_PROVIDER;
            } else if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                provider = LocationManager.NETWORK_PROVIDER;
            } else {
                addMessage("Çip", "Konum hizmeti kapalı. Android'in konum ayarlarını açıyorum; açtıktan sonra komutu yeniden ver.");
                try {
                    startActivityForResult(
                            new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), REQUEST_NATIVE_ACTIVITY);
                } catch (Exception error) {
                    Log.e("Cip", "Unable to open Android location settings.", error);
                    addMessage("Hata", "Android konum ayarları açılamadı; konum paylaşılmadı.");
                    resumeWakeWordServiceIfActive();
                }
                return;
            }
        } catch (SecurityException error) {
            addMessage("Hata", "Konum izni kullanılamıyor; konum paylaşılmadı.");
            resumeWakeWordServiceIfActive();
            return;
        }

        addMessage("Çip", "Yalnız bu istek için güncel konum alınıyor...");
        locationTimeout = () -> finishLocationShare(action, null);
        locationRequestActive = true;
        locationHandler.postDelayed(locationTimeout, LOCATION_FIX_TIMEOUT_MS);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                locationCancellation = new CancellationSignal();
                locationManager.getCurrentLocation(provider, locationCancellation, getMainExecutor(),
                        location -> finishLocationShare(action, location));
            } else {
                locationListener = new LocationListener() {
                    @Override
                    public void onLocationChanged(Location location) {
                        finishLocationShare(action, location);
                    }
                };
                locationManager.requestLocationUpdates(provider, 0, 0, locationListener, Looper.getMainLooper());
            }
        } catch (SecurityException error) {
            finishLocationShare(action, null);
            addMessage("Hata", "Android konum iznini vermedi; konum paylaşılmadı.");
        } catch (IllegalArgumentException error) {
            Log.e("Cip", "The location provider rejected the one-shot request.", error);
            finishLocationShare(action, null);
        }
    }

    private void finishLocationShare(DeviceCommandRouter.Result action, Location location) {
        if (!locationRequestActive || isFinishing() || isDestroyed()) {
            return;
        }
        locationRequestActive = false;
        cancelLocationRequest();
        if (location == null) {
            addMessage("Hata", "Güncel konum alınamadı; hiçbir konum paylaşılmadı. Konum hizmetini kontrol edip yeniden dene.");
            resumeWakeWordServiceIfActive();
            return;
        }
        String link = DeviceActionExecutor.mapsLink(location.getLatitude(), location.getLongitude());
        if (action.action == DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT) {
            String message = "Konumum: " + link;
            confirmDeviceAction(
                    "Konum SMS'i gönderilsin mi?",
                    "Alıcı: " + action.phoneNumber + "\nKonum bağlantısı: " + link
                            + "\nOnaylarsan bu SMS gönderim isteği telefona iletilecek; teslimat doğrulanamaz.",
                    "Gönder",
                    DeviceCommandRouter.Action.SEND_LOCATION_TO_CONTACT,
                    () -> sendDirectSms(action.phoneNumber, message));
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_TEXT, "Konumum: " + link);
        try {
            startActivityForResult(Intent.createChooser(share, "Konumumu paylaş"),
                    REQUEST_NATIVE_ACTIVITY);
            addMessage("Çip", "Güncel konum bağlantısı paylaşım ekranına açıldı; henüz gönderilmedi.");
        } catch (Exception error) {
            Log.e("Cip", "Unable to open the location sharing sheet.", error);
            addMessage("Hata", "Konum paylaşım ekranı açılamadı.");
            resumeWakeWordServiceIfActive();
        }
    }

    private void cancelLocationRequest() {
        locationRequestActive = false;
        if (locationTimeout != null) {
            locationHandler.removeCallbacks(locationTimeout);
            locationTimeout = null;
        }
        if (locationManager != null && locationListener != null) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (SecurityException error) {
                Log.w("Cip", "Location permission changed while ending a one-shot request.", error);
            }
            locationListener = null;
        }
        if (locationCancellation != null) {
            locationCancellation.cancel();
            locationCancellation = null;
        }
    }

    private void launchDeviceAction(DeviceCommandRouter.Action action, String phoneNumber, String payload) {
        pauseWakeWordService();
        if (messageInput != null) {
            InputMethodManager inputMethodManager =
                    (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (inputMethodManager != null && messageInput.getWindowToken() != null) {
                inputMethodManager.hideSoftInputFromWindow(messageInput.getWindowToken(), 0);
            }
        }
        try {
            switch (action) {
                case OPEN_FILE:
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("*/*");
                    startActivityForResult(picker, REQUEST_OPEN_FILE);
                    break;
                case CREATE_CALENDAR_EVENT:
                    confirmExternalAction(
                            "Takvim etkinliği oluştur?",
                            "Android takvim uygulamasında yeni bir etkinlik taslağı açılacak.",
                            () -> {
                                Intent event = new Intent(Intent.ACTION_INSERT);
                                event.setData(CalendarContract.Events.CONTENT_URI);
                                event.putExtra(CalendarContract.Events.TITLE, "Çip ile etkinlik");
                                event.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,
                                        System.currentTimeMillis() + 60 * 60 * 1000L);
                                event.putExtra(CalendarContract.EXTRA_EVENT_END_TIME,
                                        System.currentTimeMillis() + 2 * 60 * 60 * 1000L);
                                startActivityForResult(event, REQUEST_NATIVE_ACTIVITY);
                            });
                    break;
                case PICK_PHONE_TO_CALL:
                    startActivityForResult(new Intent(Intent.ACTION_PICK,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQUEST_PICK_CALL);
                    break;
                case PICK_PHONE_FOR_SMS:
                    startActivityForResult(new Intent(Intent.ACTION_PICK,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQUEST_PICK_SMS);
                    break;
                case DIAL_NUMBER:
                    if (!hasPermission(Manifest.permission.CALL_PHONE)) {
                        DeviceCommandRouter.Result pending = new DeviceCommandRouter.Result(
                                action, phoneNumber, null, payload);
                        requestDevicePermission(pending, REQUEST_DEVICE_CALL,
                                new String[]{Manifest.permission.CALL_PHONE}, "telefon araması");
                        return;
                    }
                    confirmDeviceAction(
                            "Arama başlatılsın mı?",
                            "Numara: " + phoneNumber
                                    + "\nOnaylarsan telefon araması başlatılacak. Görüşmenin bağlandığı doğrulanamaz.",
                            "Ara",
                            DeviceCommandRouter.Action.DIAL_NUMBER,
                            () -> {
                                startActivityForResult(new Intent(Intent.ACTION_CALL,
                                        Uri.fromParts("tel", phoneNumber, null)), REQUEST_NATIVE_ACTIVITY);
                                addMessage("Çip", "Arama isteği telefona iletildi; görüşmenin bağlandığını doğrulayamıyorum.");
                            });
                    break;
                case COMPOSE_SMS:
                    if (payload == null || payload.trim().isEmpty()) {
                        confirmExternalAction(
                                "Mesaj taslağı oluştur?",
                                "Alıcı: " + phoneNumber
                                        + "\nSMS uygulamasında bir taslak açılacak; mesaj otomatik gönderilmeyecek.",
                                () -> startActivityForResult(new Intent(Intent.ACTION_SENDTO,
                                        Uri.fromParts("smsto", phoneNumber, null)), REQUEST_NATIVE_ACTIVITY));
                        break;
                    }
                    if (!hasPermission(Manifest.permission.SEND_SMS)) {
                        DeviceCommandRouter.Result pending = new DeviceCommandRouter.Result(
                                action, phoneNumber, null, payload);
                        requestDevicePermission(pending, REQUEST_DEVICE_SMS,
                                new String[]{Manifest.permission.SEND_SMS}, "SMS gönderimi");
                        return;
                    }
                    confirmDeviceAction(
                            "Mesaj gönderilsin mi?",
                            "Alıcı: " + phoneNumber + "\nMesaj:\n" + payload
                                    + "\nOnaylarsan SMS gönderim isteği telefona iletilecek; teslimat doğrulanamaz.",
                            "Gönder",
                            DeviceCommandRouter.Action.COMPOSE_SMS,
                            () -> sendDirectSms(phoneNumber, payload));
                    break;
                case SHARE_LOCATION:
                case SEND_LOCATION_TO_CONTACT:
                    executeDeviceAction(new DeviceCommandRouter.Result(action, phoneNumber, null, payload));
                    break;
                case OPEN_APP:
                    confirmExternalAction(
                            "Uygulamayı aç?",
                            "Talep edilen uygulama: " + payload + "\nUygulama dış katmana aktarılır; sonraki adımlar doğrulanamaz.",
                            () -> openKnownApp(payload));
                    break;
                case WEB_SEARCH:
                    confirmExternalAction(
                            "Web aramasını aç?",
                            "Arama: " + payload + "\nArama tarayıcı/dış uygulamada yapılır; sonuç bu uygulamadan doğrulanamaz.",
                            () -> {
                                String query = Uri.encode(payload == null ? "" : payload);
                                startActivityForResult(new Intent(Intent.ACTION_VIEW,
                                        Uri.parse("https://www.google.com/search?q=" + query)), REQUEST_NATIVE_ACTIVITY);
                            });
                    break;
                case OPEN_NAVIGATION:
                    confirmExternalAction(
                            "Yol tarifini aç?",
                            "Hedef: " + payload + "\nHarita uygulamasına aktarılır; rota sonucu doğrulanamaz.",
                            () -> {
                                String destination = payload == null ? "" : payload.trim();
                                Uri mapUri = destination.isEmpty()
                                        ? Uri.parse("geo:0,0")
                                        : Uri.parse("google.navigation:q=" + Uri.encode(destination));
                                startActivityForResult(new Intent(Intent.ACTION_VIEW, mapUri), REQUEST_NATIVE_ACTIVITY);
                            });
                    break;
                case PLAY_MUSIC:
                    confirmExternalAction(
                            "Müzik aramasını aç?",
                            "İstek: " + payload + "\nMüzik uygulaması dış katmana aktarılır; oynatma sonucu doğrulanamaz.",
                            () -> openMusic(payload));
                    break;
            }
        } catch (Exception error) {
            Log.e("Cip", "Unable to open Android device action " + action + ".", error);
            addMessage("Hata", DeviceActionErrorMapper.message(action, error));
            resumeWakeWordServiceIfActive();
        }
    }

    private void confirmExternalAction(String title, String message, Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Aç ve devam et", (dialog, which) -> {
                    action.run();
                    addMessage("BİLGİ", "İşlem dış uygulamaya aktarıldı. Sonuç bu uygulamadan doğrulanamaz.");
                })
                .setNegativeButton("İptal", (dialog, which) -> {
                    addMessage("BİLGİ", "İşlem iptal edildi.");
                    resumeWakeWordServiceIfActive();
                })
                .show();
    }

    private void confirmDeviceAction(String title, String message, String positiveLabel,
                                     DeviceCommandRouter.Action actionType, Runnable action) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(positiveLabel, (dialog, which) -> {
                    try {
                        action.run();
                    } catch (Exception error) {
                        Log.e("Cip", "Unable to perform confirmed device action " + actionType + ".", error);
                        addMessage("Hata", DeviceActionErrorMapper.message(actionType, error));
                        resumeWakeWordServiceIfActive();
                    }
                })
                .setNegativeButton("İptal", (dialog, which) -> {
                    addMessage("BİLGİ", "İşlem iptal edildi; arama veya mesaj gönderilmedi.");
                    resumeWakeWordServiceIfActive();
                })
                .show();
    }

    private void openMusicApp() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_APP_MUSIC);
        Intent installed = getPackageManager().getLaunchIntentForPackage("com.spotify.music");
        if (installed != null) {
            startActivity(installed);
            return;
        }
        startActivity(intent);
    }

    private void openSupportedApp(String appName) {
        if (appName == null) {
            throw new IllegalArgumentException("Uygulama seçilmedi.");
        }
        String normalized = appName.toLowerCase(Locale.ROOT).trim();
        Intent intent = null;
        String packageName = null;
        if (normalized.contains("harita")) {
            packageName = "com.google.android.apps.maps";
        } else if (normalized.contains("spotify")) {
            packageName = "com.spotify.music";
        } else if (normalized.contains("youtube")) {
            packageName = "com.google.android.apps.youtube.music";
        } else if (normalized.contains("telefon")) {
            intent = new Intent(Intent.ACTION_DIAL);
        } else if (normalized.contains("mesaj")) {
            intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"));
        } else if (normalized.contains("takvim")) {
            intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_APP_CALENDAR);
        } else if (normalized.contains("dosya")) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
        } else if (normalized.contains("kamera")) {
            intent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
        }

        if (packageName != null) {
            intent = getPackageManager().getLaunchIntentForPackage(packageName);
            if (intent == null && normalized.contains("harita")) {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"));
            }
        }
        if (intent == null) {
            throw new android.content.ActivityNotFoundException(
                    "Desteklenen uygulama bu cihazda bulunamadı.");
        }
        startActivity(intent);
    }

    private void handlePickedPhone(Uri contactUri, boolean composeSms) {
        if (contactUri == null) {
            resumeWakeWordServiceIfActive();
            return;
        }
        String number = null;
        try (Cursor cursor = getContentResolver().query(contactUri,
                new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                number = cursor.getString(0);
            }
        } catch (Exception error) {
            Log.e("Cip", "Unable to read the selected contact.", error);
            addMessage("Hata", DeviceActionErrorMapper.message(
                    composeSms ? DeviceCommandRouter.Action.PICK_PHONE_FOR_SMS
                            : DeviceCommandRouter.Action.PICK_PHONE_TO_CALL, error));
            resumeWakeWordServiceIfActive();
            return;
        }
        if (number == null || number.trim().isEmpty()) {
            addMessage("Hata", "Seçilen kişide kullanılabilir bir telefon numarası yok.");
            resumeWakeWordServiceIfActive();
            return;
        }
        launchDeviceAction(composeSms ? DeviceCommandRouter.Action.COMPOSE_SMS
                : DeviceCommandRouter.Action.DIAL_NUMBER, number, null);
    }

    private void openKnownApp(String appName) {
        String normalized = appName == null ? "" : WakeCommandParser.normalize(appName);
        String packageName;
        switch (normalized) {
            case "whatsapp":
                packageName = "com.whatsapp";
                break;
            case "instagram":
                packageName = "com.instagram.android";
                break;
            case "telegram":
                packageName = "org.telegram.messenger";
                break;
            case "youtube":
            case "you tube":
                packageName = "com.google.android.youtube";
                break;
            case "spotify":
                packageName = "com.spotify.music";
                break;
            case "gmail":
                packageName = "com.google.android.gm";
                break;
            case "chrome":
                packageName = "com.android.chrome";
                break;
            case "kamera":
                packageName = "com.android.camera";
                break;
            case "harita":
            case "haritalar":
                packageName = "com.google.android.apps.maps";
                break;
            default:
                throw new IllegalArgumentException("Bu uygulama güvenli uygulama listesinde yok.");
        }
        Intent intent = getPackageManager().getLaunchIntentForPackage(packageName);
        if (intent == null) {
            throw new IllegalStateException(appName + " uygulaması bu cihazda yüklü değil.");
        }
        startActivityForResult(intent, REQUEST_NATIVE_ACTIVITY);
    }

    private void openMusic(String query) {
        Intent spotify = getPackageManager().getLaunchIntentForPackage("com.spotify.music");
        if (spotify != null) {
            if (query != null && !query.isEmpty()) {
                Intent search = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("spotify:search:" + Uri.encode(query)));
                try {
                    startActivityForResult(search, REQUEST_NATIVE_ACTIVITY);
                    return;
                } catch (RuntimeException ignored) {
                }
            }
            startActivityForResult(spotify, REQUEST_NATIVE_ACTIVITY);
            return;
        }

        Intent youtubeMusic = getPackageManager().getLaunchIntentForPackage("com.google.android.apps.youtube.music");
        if (youtubeMusic != null) {
            startActivityForResult(youtubeMusic, REQUEST_NATIVE_ACTIVITY);
            return;
        }
        throw new IllegalStateException("Spotify veya YouTube Music bu cihazda yüklü değil.");
    }

    private String selectedFileName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception error) {
            return uri.getLastPathSegment();
        }
        return uri.getLastPathSegment();
    }

    private void startRecording() {
        try {
            recordingFile = new File(getCacheDir(), "cip-" + System.currentTimeMillis() + ".m4a");
            recorder = new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(16000);
            recorder.setAudioEncodingBitRate(64000);
            recorder.setMaxFileSize(20_000_000L);
            recorder.setMaxDuration(120_000);
            recorder.setOutputFile(recordingFile.getAbsolutePath());
            recorder.setOnInfoListener((mediaRecorder, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    runOnUiThread(this::finishRecording);
                }
            });
            recorder.prepare();
            recorder.start();
            recording = true;
            recordButton.setText(R.string.record_stop_button);
            recordButton.setContentDescription(getString(R.string.record_stop_content_description));
            styleButton(recordButton, getColor(R.color.palette_recording),
                    getColor(R.color.palette_text_header), getColor(R.color.palette_border_danger));
            animateTap(recordButton);
            Toast.makeText(this, "Dinliyorum...", Toast.LENGTH_SHORT).show();
        } catch (Exception error) {
            releaseRecorder();
            Toast.makeText(this, "Kayıt başlatılamadı: " + error.getMessage(), Toast.LENGTH_LONG).show();
            resumeWakeWordServiceIfActive();
        }
    }

    private void finishRecording() {
        if (!recording) {
            return;
        }
        recording = false;
        recordButton.setText(R.string.record_button);
        recordButton.setContentDescription(getString(R.string.record_content_description));
        styleButton(recordButton, getColor(R.color.palette_surface_raised),
                getColor(R.color.palette_text_primary), getColor(R.color.palette_border));
        try {
            recorder.stop();
            releaseRecorder();
            if (recordingFile == null || !recordingFile.isFile() || recordingFile.length() < 1000) {
                Toast.makeText(this, "Kayıt çok kısa; tekrar deneyebilirsin.", Toast.LENGTH_SHORT).show();
                deleteRecording();
                resumeWakeWordServiceIfActive();
                return;
            }
            uploadRecording(recordingFile);
        } catch (RuntimeException error) {
            releaseRecorder();
            deleteRecording();
            Toast.makeText(this, "Kayıt tamamlanamadı; biraz daha uzun konuşup tekrar dene.", Toast.LENGTH_LONG).show();
            resumeWakeWordServiceIfActive();
        }
    }

    private void uploadRecording(File audioFile) {
        setBusy(true);
        final String history = conversationHistory.toJson();
        renderMessage("Sen", "🎙 Ses gönderiliyor...");
        network.execute(() -> {
            try {
                JSONObject result = postAudio(audioFile, history);
                String transcript = result.optString("transkript", "");
                String answer = result.optString("cevap", "");
                runOnUiThread(() -> {
                    if (!transcript.isEmpty()) {
                        if (!answer.isEmpty()) {
                            conversationHistory.addTurn(transcript, answer);
                        }
                        renderMessage("Sen", transcript);
                    }
                    showAnswer(answer.isEmpty() ? "Bir yanıt alınamadı." : answer);
                });
            } catch (Exception error) {
                runOnUiThread(() -> showError(error));
            } finally {
                deleteRecording();
                runOnUiThread(() -> setBusy(false));
            }
        });
    }

    private String postForm(String path, String... values) throws Exception {
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < values.length; i += 2) {
            if (form.length() > 0) {
                form.append('&');
            }
            form.append(encode(values[i])).append('=').append(encode(values[i + 1]));
        }
        HttpURLConnection connection = openConnection(path);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        try (OutputStream output = connection.getOutputStream()) {
            output.write(form.toString().getBytes(StandardCharsets.UTF_8));
        }
        return readResponse(connection);
    }

    private JSONObject postAudio(File audioFile, String history) throws Exception {
        String boundary = "CipBoundary" + UUID.randomUUID().toString().replace("-", "");
        HttpURLConnection connection = openConnection("/ses?format=json");
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        try (OutputStream output = connection.getOutputStream();
             FileInputStream input = new FileInputStream(audioFile)) {
            writeFormPart(output, boundary, "session", sessionId());
            writeFormPart(output, boundary, "gecmis", history);
            output.write(("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"recording.m4a\"\r\n"
                    + "Content-Type: audio/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        return new JSONObject(readResponse(connection));
    }

    private void writeFormPart(OutputStream output, String boundary, String name, String value) throws Exception {
        output.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private HttpURLConnection openConnection(String path) throws Exception {
        String server = preferences.getString(KEY_SERVER_URL, "");
        String secret = readApiKey();
        if (server.isEmpty() || secret.isEmpty()) {
            throw new IllegalStateException("Sunucu adresi veya API anahtarı ayarlanmamış.");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(server + path).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(90000);
        connection.setRequestProperty("Authorization", "Bearer " + secret);
        connection.setRequestProperty("Accept", "application/json, text/plain");
        return connection;
    }

    private String readResponse(HttpURLConnection connection) throws Exception {
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new ChatErrorMapper.ServerResponseException(status);
            }
            InputStream stream = connection.getInputStream();
            StringBuilder body = new StringBuilder();
            if (stream != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        body.append(line);
                    }
                }
            }
            return body.toString();
        } finally {
            connection.disconnect();
        }
    }

    private void showAnswer(String answer) {
        renderMessage("Çip", answer);
        if (ttsReady && !answer.isEmpty()) {
            int result = textToSpeech.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "cip-answer");
            if (result == TextToSpeech.ERROR) {
                resumeWakeWordServiceIfActive();
            }
        } else {
            resumeWakeWordServiceIfActive();
        }
    }

    private void showError(Exception error) {
        Log.e("Cip", "Chat or device request failed.", error);
        addMessage("Hata", ChatErrorMapper.message(error));
        resumeWakeWordServiceIfActive();
    }

    private void addMessage(String sender, String text) {
        conversationHistory.append(sender, text);
        renderMessage(sender, text);
    }

    private void renderMessage(String sender, String text) {
        boolean isUser = sender.equals("Sen");
        boolean isError = sender.equals("Hata");
        LinearLayout message = new LinearLayout(this);
        message.setOrientation(LinearLayout.VERTICAL);
        message.setGravity(isUser ? Gravity.END : Gravity.START);
        message.setPadding(0, 0, 0, dp(8));
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        bubble.setBackground(roundedBackground(
                getColor(isError ? R.color.palette_danger_surface
                        : isUser ? R.color.palette_primary_soft : R.color.palette_surface_raised),
                dp(18), getColor(isError ? R.color.palette_border_danger
                        : isUser ? R.color.palette_header_start : R.color.palette_border)));
        TextView author = new TextView(this);
        author.setText(isUser ? R.string.message_author_user
                : sender.equals("Çip") ? R.string.message_author_assistant : R.string.message_author_info);
        author.setTextSize(10);
        author.setLetterSpacing(0.08f);
        author.setTypeface(null, android.graphics.Typeface.BOLD);
        author.setTextColor(getColor(isUser ? R.color.palette_accent
                : isError ? R.color.palette_danger
                : sender.equals("Çip") ? R.color.palette_accent : R.color.palette_warning));
        bubble.addView(author);
        TextView body = new TextView(this);
        body.setText(text);
        body.setTextSize(15);
        body.setTextColor(getColor(R.color.palette_text_primary));
        body.setLineSpacing(dp(2), 1.0f);
        body.setPadding(0, dp(3), 0, 0);
        bubble.setContentDescription(author.getText() + ": " + text);
        int conversationWidth = getResources().getDisplayMetrics().widthPixels - dp(68);
        body.setMaxWidth(Math.max(dp(120), (int) (conversationWidth * 0.8f) - dp(28)));
        bubble.addView(body);
        message.addView(bubble, new LinearLayout.LayoutParams(-2, -2));
        conversation.addView(message, new LinearLayout.LayoutParams(-1, -2));
        if (animationsEnabled()) {
            message.setAlpha(0f);
            message.setTranslationY(dp(8));
            message.animate().alpha(1f).translationY(0).setDuration(180).start();
        }
        conversationScroll.post(() -> conversationScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void animateTap(View view) {
        if (!animationsEnabled()) {
            return;
        }
        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100)
                .withEndAction(() -> view.animate().scaleX(1f).scaleY(1f)
                        .setDuration(140).start())
                .start();
    }

    private boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
    }

    private void setBusy(boolean value) {
        busy = value;
        sendButton.setEnabled(!value);
        recordButton.setEnabled(!value);
        messageInput.setEnabled(!value);
        sendButton.setText(value ? "…" : getString(R.string.send_button));
        sendButton.setContentDescription(getString(value
                ? R.string.send_busy_content_description
                : R.string.send_content_description));
        sendButton.setAlpha(value ? 0.65f : 1f);
        if (assistantThinking != null) {
            assistantStatusHandler.removeCallbacks(assistantThinkingRunnable);
            assistantThinking.setVisibility(value ? View.VISIBLE : View.GONE);
            if (value) {
                assistantThinkingDots = 0;
                assistantThinking.setText(R.string.conversation_loading);
                assistantStatusHandler.postDelayed(assistantThinkingRunnable, 450);
            }
        }
    }

    private boolean ensureConfigured() {
        if (preferences.getString(KEY_SERVER_URL, "").isEmpty() || !hasApiKey()) {
            showSettings();
            return false;
        }
        if (busy) {
            return false;
        }
        return true;
    }

    private boolean hasApiKey() {
        try {
            return !readApiKey().isEmpty();
        } catch (IllegalStateException error) {
            Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private String sessionId() {
        return preferences.getString(KEY_SESSION, "");
    }

    private String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private String trimTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void saveApiKey(String apiKey) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());
        byte[] encrypted = cipher.doFinal(apiKey.getBytes(StandardCharsets.UTF_8));
        String value = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        preferences.edit().putString(KEY_API_SECRET, value).apply();
    }

    private String readApiKey() {
        String stored = preferences.getString(KEY_API_SECRET, "");
        if (stored.isEmpty()) {
            return "";
        }
        try {
            String[] parts = stored.split(":", 2);
            if (parts.length != 2) {
                throw new IllegalStateException("Saklanan API anahtarı okunamadı.");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.DEFAULT)));
            return new String(cipher.doFinal(Base64.decode(parts[1], Base64.DEFAULT)), StandardCharsets.UTF_8);
        } catch (Exception error) {
            throw new IllegalStateException("Cihazdaki API anahtarı çözülemedi; Ayarlar'dan yeniden gir.", error);
        }
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        java.security.Key existing = keyStore.getKey(KEYSTORE_ALIAS, null);
        if (existing instanceof SecretKey) {
            return (SecretKey) existing;
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private void clearApiKey() throws Exception {
        preferences.edit().remove(KEY_API_SECRET).apply();
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
            keyStore.deleteEntry(KEYSTORE_ALIAS);
        }
    }

    private void releaseRecorder() {
        if (recorder != null) {
            recorder.release();
            recorder = null;
        }
    }

    private void deleteRecording() {
        if (recordingFile != null) {
            if (recordingFile.exists() && !recordingFile.delete()) {
                runOnUiThread(() -> Toast.makeText(this, "Geçici ses dosyası silinemedi.", Toast.LENGTH_LONG).show());
            }
            recordingFile = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MICROPHONE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startRecording();
            } else {
                Toast.makeText(this, "Sesli komut için mikrofon izni gerekli.", Toast.LENGTH_LONG).show();
                resumeWakeWordServiceIfActive();
            }
        } else if (requestCode == REQUEST_WAKE_MICROPHONE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startWakeWordAfterPermissions();
            } else {
                updateWakeStatus("Sürekli dinleme için mikrofon izni gerekli.");
            }
        } else if (requestCode == REQUEST_NOTIFICATIONS) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    || (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED)) {
                startWakeWordAfterPermissions();
            } else {
                updateWakeStatus("Sürekli dinleme bildirimi için bildirim izni gerekli.");
            }
        } else if (requestCode == REQUEST_DEVICE_CONTACTS
                || requestCode == REQUEST_DEVICE_CALL
                || requestCode == REQUEST_DEVICE_SMS
                || requestCode == REQUEST_DEVICE_LOCATION) {
            DeviceCommandRouter.Result pending = pendingDeviceAction;
            pendingDeviceAction = null;
            String requiredPermission = requestCode == REQUEST_DEVICE_CONTACTS
                    ? Manifest.permission.READ_CONTACTS
                    : requestCode == REQUEST_DEVICE_CALL
                    ? Manifest.permission.CALL_PHONE
                    : requestCode == REQUEST_DEVICE_SMS
                    ? Manifest.permission.SEND_SMS
                    : Manifest.permission.ACCESS_FINE_LOCATION;
            if (!hasPermission(requiredPermission)) {
                String label = requestCode == REQUEST_DEVICE_CONTACTS ? "Kişilere erişim"
                        : requestCode == REQUEST_DEVICE_CALL ? "telefon araması"
                        : requestCode == REQUEST_DEVICE_SMS ? "SMS/konum paylaşımı"
                        : "kesin konum";
                addMessage("Hata", label + " izni verilmedi; işlem yapılmadı.");
                if (!shouldShowRequestPermissionRationale(requiredPermission)) {
                    showAppPermissionSettings(label);
                }
                resumeWakeWordServiceIfActive();
            } else if (pending != null) {
                executeDeviceAction(pending);
            }
        }
    }

    @Override
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter();
        filter.addAction(WakeWordService.ACTION_STATUS);
        filter.addAction(WakeWordService.ACTION_COMMAND);
        filter.addAction(WakeWordService.ACTION_LOCAL_COMMAND);
        filter.addAction(WakeWordService.ACTION_RESULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(wakeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(wakeReceiver, filter);
        }
        wakeReceiverRegistered = true;
        if (WakeWordService.isRunning()) {
            updateWakeStatus("Hey Çip için cihaz üstünde dinleme açık.");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        String pendingNativeCommand = preferences.getString(
                WakeWordService.PENDING_NATIVE_COMMAND, "");
        if (!pendingNativeCommand.isEmpty()) {
            preferences.edit().remove(WakeWordService.PENDING_NATIVE_COMMAND).apply();
            handleAssistantCommand(pendingNativeCommand);
        }
        transferPollEnabled = true;
        transferHandler.removeCallbacks(transferPollRunnable);
        pollTransferActions(false);
        transferHandler.postDelayed(transferPollRunnable, TRANSFER_POLL_INTERVAL_MS);
    }

    @Override
    protected void onStop() {
        transferPollEnabled = false;
        transferHandler.removeCallbacks(transferPollRunnable);
        if (wakeReceiverRegistered) {
            unregisterReceiver(wakeReceiver);
            wakeReceiverRegistered = false;
        }
        super.onStop();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_OPEN_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                addMessage("Çip", "Seçilen dosya: " + selectedFileName(data.getData()));
            } else if (resultCode == RESULT_CANCELED) {
                addMessage("BİLGİ", "Dosya seçimi iptal edildi.");
            }
            resumeWakeWordServiceIfActive();
        } else if (requestCode == REQUEST_PICK_CALL || requestCode == REQUEST_PICK_SMS) {
            if (resultCode == RESULT_OK && data != null) {
                handlePickedPhone(data.getData(), requestCode == REQUEST_PICK_SMS);
            } else {
                addMessage("BİLGİ", "Kişi seçimi iptal edildi.");
                resumeWakeWordServiceIfActive();
            }
        } else if (requestCode == REQUEST_NATIVE_ACTIVITY) {
            if (resultCode == RESULT_CANCELED) {
                addMessage("BİLGİ", "Dış uygulama işlemi iptal edildi.");
            }
            resumeWakeWordServiceIfActive();
        } else if (requestCode == REQUEST_TRANSFER_SAVE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                try {
                    copyVerifiedDownload(data.getData());
                    Toast.makeText(this, "Dosya doğrulanıp kaydedildi.", Toast.LENGTH_LONG).show();
                    deletePendingTransferDownload();
                    pollTransferActions(true);
                } catch (Exception error) {
                    showTransferError(error);
                    offerDownloadSaveRetry();
                }
            } else if (transferDownloadFile != null) {
                offerDownloadSaveRetry();
            }
        } else if (requestCode == REQUEST_TRANSFER_UPLOAD) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                preparePhoneUpload(data.getData());
            } else {
                transferUploadBusy = false;
                transferActionAwaitingUpload = null;
                updateTransferStatus("Dosya seçimi iptal edildi.");
            }
        }
    }

    private void offerDownloadSaveRetry() {
        updateTransferStatus("Dosya doğrulandı; kaydetmek için dokunup konum seç.");
        transferStatus.setOnClickListener(view ->
                requestDownloadDestination(transferActionAwaitingSave, transferDownloadFile));
    }

    @Override
    protected void onDestroy() {
        transferHandler.removeCallbacksAndMessages(null);
        assistantStatusHandler.removeCallbacksAndMessages(null);
        cancelLocationRequest();
        locationHandler.removeCallbacksAndMessages(null);
        if (isFinishing()) {
            deletePendingTransferDownload();
            deletePendingTransferUpload();
        }
        if (recording && recorder != null) {
            try {
                recorder.stop();
            } catch (RuntimeException ignored) {
                // Ignore invalid short recordings while the activity is closing.
            }
            releaseRecorder();
            deleteRecording();
        }
        if (textToSpeech != null) {
            textToSpeech.stop();
            textToSpeech.shutdown();
        }
        network.shutdownNow();
        super.onDestroy();
    }
}
