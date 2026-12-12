package com.github.meatcar.splitvoice;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

public final class AudioRoutingProbeActivity extends Activity {
    private static final int RECORD_PERMISSION = 1;
    private static final int SAMPLE_RATE = 48000;
    // Serialize runs and result loading, including across Activity recreation.
    private static final ExecutorService AUDIO = Executors.newSingleThreadExecutor();
    private static final Pattern DEVICE_IDENTIFIERS = Pattern.compile(
            "(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b"
            + "|\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b"
            + "|\\b(?:address|uid|device[ _-]?id)\\s*[:=]\\s*[^\\s,;)\\]]+");

    private ScrollView scroll;
    private TextView status;
    private Button start;
    private Button end;
    private LinearLayout resultActions;
    private AtomicFile resultFile;
    private String result;
    private Session session;
    private boolean visible;
    private boolean permissionPending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        permissionPending = state != null && state.getBoolean("permissionPending");
        resultFile = new AtomicFile(new File(getFilesDir(), "audio-routing-probe.txt"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(16 * getResources().getDisplayMetrics().density);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left + margin, bars.top + margin, bars.right + margin, bars.bottom + margin);
            return insets;
        });
        scroll = new ScrollView(this);
        status = new TextView(this);
        status.setTextIsSelectable(true);
        status.setText(R.string.probe_check);
        scroll.addView(status);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        start = addButton(root, R.string.probe_start, view -> requestStart());
        start.setEnabled(false);
        end = addButton(root, R.string.probe_end, view -> stopProbe());
        end.setVisibility(View.GONE);
        resultActions = new LinearLayout(this);
        resultActions.setOrientation(LinearLayout.VERTICAL);
        addButton(resultActions, R.string.probe_copy, view -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText(getString(R.string.probe_title), result));
            Toast.makeText(this, R.string.probe_copied, Toast.LENGTH_SHORT).show();
        });
        addButton(resultActions, R.string.probe_share, view -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, result),
                getString(R.string.probe_share))));
        resultActions.setVisibility(View.GONE);
        root.addView(resultActions);
        setContentView(root);

        AUDIO.execute(() -> {
            String saved = loadResult();
            runOnUiThread(() -> {
                if (isDestroyed() || session != null) return;
                start.setEnabled(!permissionPending);
                if (saved != null && result == null) {
                    showResult(saved);
                    status.setText(getString(R.string.probe_status_with_details,
                            getString(R.string.probe_check), saved));
                }
            });
        });
    }

    private Button addButton(LinearLayout parent, int label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(listener);
        parent.addView(button);
        return button;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("permissionPending", permissionPending);
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override protected void onPause() {
        stopProbe();
        super.onPause();
    }

    @Override protected void onStop() {
        visible = false;
        super.onStop();
    }

    private void requestStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startProbe();
        } else {
            permissionPending = true;
            start.setEnabled(false);
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RECORD_PERMISSION);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != RECORD_PERMISSION || !permissionPending) return;
        permissionPending = false;
        start.setEnabled(true);
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (visible) startProbe();
        } else {
            status.setText(getString(R.string.probe_status_with_details,
                    getString(R.string.probe_permission),
                    result == null ? getString(R.string.probe_check) : result));
            scroll.scrollTo(0, 0);
        }
    }

    private void startProbe() {
        if (session != null) return;
        status.setText(R.string.probe_starting);
        scroll.scrollTo(0, 0);
        start.setVisibility(View.GONE);
        resultActions.setVisibility(View.GONE);
        end.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        session = new Session();
        AUDIO.execute(session);
    }

    private void stopProbe() {
        if (session == null || session.stopped) return;
        session.stopped = true;
        end.setEnabled(false);
        status.setText(R.string.probe_stopping);
    }

    private void showResult(String text) {
        result = text;
        status.setText(text);
        scroll.scrollTo(0, 0);
        resultActions.setVisibility(View.VISIBLE);
    }

    private String loadResult() {
        try {
            return new String(resultFile.readFully(), StandardCharsets.UTF_8);
        } catch (FileNotFoundException missing) {
            return null;
        } catch (IOException | RuntimeException error) {
            return errorText(R.string.probe_load_error, error);
        }
    }

    private void saveResult(String text) throws IOException {
        FileOutputStream output = resultFile.startWrite();
        try {
            output.write(text.getBytes(StandardCharsets.UTF_8));
            resultFile.finishWrite(output);
        } catch (IOException | RuntimeException error) {
            resultFile.failWrite(output);
            throw error;
        }
    }

    private String redact(String text) {
        return DEVICE_IDENTIFIERS.matcher(text).replaceAll(getString(R.string.probe_redacted));
    }

    private String errorText(int stage, Exception error) {
        StringWriter trace = new StringWriter();
        error.printStackTrace(new PrintWriter(trace));
        return redact(getString(R.string.probe_error, getString(stage), trace.toString()));
    }

    private final class Session implements Runnable {
        private final StringBuilder log = new StringBuilder();
        private final ProbeObservations observations = new ProbeObservations();
        private volatile boolean stopped;

        @Override @SuppressLint("MissingPermission") // Start requires RECORD_AUDIO.
        public void run() {
            AudioManager manager = null;
            AudioRecord record = null;
            AudioTrack track = null;
            boolean modeRequested = false;
            try {
                String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                append(R.string.probe_header, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE,
                        Build.VERSION.SDK_INT, version);
                manager = getSystemService(AudioManager.class);
                append(R.string.probe_before, manager.getMode());
                append(R.string.probe_devices,
                        describeDevices(Arrays.asList(manager.getDevices(AudioManager.GET_DEVICES_INPUTS))),
                        describeDevices(Arrays.asList(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))));
                append(R.string.probe_comm_before, describeDevices(manager.getAvailableCommunicationDevices()));
                if (stopped) return;

                modeRequested = true;
                manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                append(R.string.probe_comm_during, describeDevices(manager.getAvailableCommunicationDevices()));
                AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
                record = new AudioRecord.Builder()
                        .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                        .setAudioFormat(format).build();
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder(format)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STREAM).build();
                append(R.string.probe_sessions, record.getAudioSessionId(), track.getAudioSessionId());
                record.startRecording();
                if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException("AudioRecord did not start");
                }
                track.play();
                observe(manager, record, track);
            } catch (PackageManager.NameNotFoundException | RuntimeException error) {
                appendError(R.string.probe_run_error, error);
            } finally {
                if (track != null) cleanUp(R.string.probe_track_error, track::release);
                if (record != null) cleanUp(R.string.probe_record_error, record::release);
                if (manager != null) {
                    AudioManager audioManager = manager;
                    if (modeRequested) {
                        cleanUp(R.string.probe_restore_error, () -> {
                            audioManager.setMode(AudioManager.MODE_NORMAL);
                            append(R.string.probe_restore);
                        });
                    }
                    cleanUp(R.string.probe_mode_error, () -> append(R.string.probe_after, audioManager.getMode()));
                }
                publishResult();
            }
        }

        private void cleanUp(int stage, Runnable action) {
            try {
                action.run();
            } catch (RuntimeException error) {
                appendError(stage, error);
            }
        }

        private void publishResult() {
            append(R.string.probe_summary, observed(observations.usbInput()),
                    observed(observations.a2dpOutput()), observed(observations.sco()), observations.overallPeak());
            try {
                saveResult(log.toString());
            } catch (IOException | RuntimeException error) {
                appendError(R.string.probe_save_error, error);
            }
            String text = log.toString();
            runOnUiThread(() -> {
                if (isDestroyed() || session != this) return;
                session = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                end.setVisibility(View.GONE);
                end.setEnabled(true);
                start.setVisibility(View.VISIBLE);
                showResult(text);
            });
        }

        private void append(int message, Object... args) {
            appendLine(redact(getString(message, args)));
        }

        private void appendError(int stage, Exception error) {
            appendLine(errorText(stage, error));
        }

        private void appendLine(String text) {
            log.append(OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                    .append(' ').append(text).append('\n');
        }

        private void observe(AudioManager manager, AudioRecord record, AudioTrack track) {
            short[] mic = new short[SAMPLE_RATE / 100];
            short[] playback = new short[mic.length];
            int played = 0;
            int written = playback.length;
            int livePeak = 0;
            long nextReport = 0;
            long intervalStart = SystemClock.elapsedRealtime();
            try {
                while (!stopped) {
                    int count = record.read(mic, 0, mic.length, AudioRecord.READ_NON_BLOCKING);
                    if (count < 0) throw new IllegalStateException("AudioRecord.read returned " + count);
                    for (int i = 0; i < count; i++) {
                        observations.sample(mic[i]);
                        livePeak = Math.max(livePeak, Math.abs((int) mic[i]));
                    }

                    if (written == playback.length) {
                        fillPlayback(playback, played);
                        written = 0;
                    }
                    count = track.write(playback, written, playback.length - written, AudioTrack.WRITE_NON_BLOCKING);
                    if (count < 0) throw new IllegalStateException("AudioTrack.write returned " + count);
                    written += count;
                    played = (played + count) % (4 * SAMPLE_RATE);

                    long now = SystemClock.elapsedRealtime();
                    if (now >= nextReport) {
                        reportRoutes(manager, record, track, livePeak);
                        livePeak = 0;
                        nextReport = now + 250;
                    }
                    if (now - intervalStart >= 5000) {
                        reportPeak(now - intervalStart);
                        intervalStart = now;
                    }
                    SystemClock.sleep(5);
                }
            } finally {
                reportPeak(SystemClock.elapsedRealtime() - intervalStart);
            }
        }

        private void reportPeak(long durationMs) {
            append(R.string.probe_interval, durationMs / 1000.0, observations.takeIntervalPeak(),
                    observations.overallPeak());
        }

        @SuppressWarnings("deprecation") // Include Android's SCO flag alongside the observed routes.
        private void reportRoutes(AudioManager manager, AudioRecord record, AudioTrack track, int livePeak) {
            StreamRoute input = new StreamRoute(record);
            StreamRoute output = new StreamRoute(track);
            boolean scoOn = manager.isBluetoothScoOn();
            AudioDeviceInfo communication = manager.getCommunicationDevice();
            String snapshot = redact(getString(R.string.probe_snapshot, input.describe("AudioRecord"),
                    output.describe("AudioTrack"), Boolean.toString(scoOn), manager.getMode(), describe(communication)));
            boolean usb = input.hasType(AudioDeviceInfo.TYPE_USB_DEVICE)
                    || input.hasType(AudioDeviceInfo.TYPE_USB_HEADSET)
                    || input.hasType(AudioDeviceInfo.TYPE_USB_ACCESSORY);
            boolean sco = scoOn || input.hasType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
                    || output.hasType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
                    || (communication != null && communication.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
            if (observations.observe(snapshot, usb, output.hasType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP), sco)) {
                appendLine(snapshot);
            }
            String live = getString(R.string.probe_live, snapshot, livePeak);
            runOnUiThread(() -> {
                if (session == this && !stopped) status.setText(live);
            });
        }
    }

    private final class StreamRoute {
        private final AudioDeviceInfo primary;
        private final List<AudioDeviceInfo> devices;

        StreamRoute(AudioRouting routing) {
            primary = routing.getRoutedDevice();
            devices = routing.getRoutedDevices();
        }

        String describe(String label) {
            return getString(R.string.probe_route, label, AudioRoutingProbeActivity.this.describe(primary),
                    describeDevices(devices));
        }

        boolean hasType(int type) {
            return (primary != null && primary.getType() == type)
                    || devices.stream().anyMatch(device -> device.getType() == type);
        }
    }

    private String observed(boolean observed) {
        return getString(observed ? R.string.probe_observed : R.string.probe_unobserved);
    }

    private String describeDevices(List<AudioDeviceInfo> devices) {
        List<String> descriptions = new ArrayList<>();
        for (AudioDeviceInfo device : devices) descriptions.add(describe(device));
        return descriptions.toString();
    }

    private String describe(AudioDeviceInfo device) {
        if (device == null) return getString(R.string.probe_no_device);
        int type = device.getType();
        return getString(R.string.probe_device, Diagnostics.INSTANCE.type(type), type, device.getProductName());
    }

    private static void fillPlayback(short[] playback, int startFrame) {
        // Quiet 250 ms tone after a second of silence, repeated every four seconds.
        Arrays.fill(playback, (short) 0);
        int toneStart = SAMPLE_RATE;
        int toneLength = SAMPLE_RATE / 4;
        for (int i = 0; i < playback.length; i++) {
            int frame = startFrame + i - toneStart;
            if (frame >= 0 && frame < toneLength) {
                double envelope = Math.min(1.0, Math.min(frame, toneLength - frame) / 240.0);
                playback[i] = (short) (2400 * envelope * Math.sin(2 * Math.PI * 600 * frame / SAMPLE_RATE));
            }
        }
    }
}
