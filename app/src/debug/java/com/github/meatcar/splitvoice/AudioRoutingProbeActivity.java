package com.github.meatcar.splitvoice;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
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
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public final class AudioRoutingProbeActivity extends Activity {
    private static final String TAG = "SplitVoiceProbe";
    private static final int RECORD_PERMISSION = 1;
    private static final int SAMPLE_RATE = 48000;
    // Serialize teardown and startup, including when rotation recreates the Activity.
    private static final ExecutorService AUDIO = Executors.newSingleThreadExecutor();

    private TextView status;
    private Session session;
    private boolean requestedPermission;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestedPermission = state != null && state.getBoolean("requestedPermission");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(16 * getResources().getDisplayMetrics().density);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left + margin, bars.top + margin, bars.right + margin, bars.bottom + margin);
            return insets;
        });
        status = new TextView(this);
        status.setTextIsSelectable(true);
        content.addView(status);
        Button close = new Button(this);
        close.setText(R.string.probe_close);
        close.setOnClickListener(view -> finish());
        content.addView(close);
        scroll.addView(content);
        setContentView(scroll);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("requestedPermission", requestedPermission);
    }

    @Override protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startProbe();
        } else if (!requestedPermission) {
            requestedPermission = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RECORD_PERMISSION);
        } else {
            status.setText(R.string.probe_permission);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == RECORD_PERMISSION && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            status.setText(R.string.probe_permission);
        }
        // onResume starts the probe when the permission dialog returns control.
    }

    @Override protected void onPause() {
        if (session != null) {
            session.stopped = true;
            session = null;
        }
        super.onPause();
    }

    private void startProbe() {
        status.setText(R.string.probe_starting);
        session = new Session();
        AUDIO.execute(session);
    }

    @SuppressWarnings("deprecation") // Phase 1 calls for logging the SCO getter alongside actual stream routes.
    private final class Session implements Runnable {
        private volatile boolean stopped;

        @Override @SuppressLint("MissingPermission") // The Activity checks RECORD_AUDIO before submitting this session.
        public void run() {
            if (stopped) return;
            AudioManager manager = getSystemService(AudioManager.class);
            AudioRouting.OnRoutingChangedListener listener =
                    routing -> Log.i(TAG, routing.getClass().getSimpleName() + " routing changed");
            Handler main = new Handler(Looper.getMainLooper());
            AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
            try {
                manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                Log.i(TAG, "Audio ports " + Arrays.stream(manager.getDevices(AudioManager.GET_DEVICES_INPUTS | AudioManager.GET_DEVICES_OUTPUTS))
                        .map(device -> (device.isSource() ? "input " : "output ") + describe(device))
                        .collect(Collectors.joining(", ", "[", "]")));
                Log.i(TAG, "Available communication devices " + manager.getAvailableCommunicationDevices()
                        .stream().map(AudioRoutingProbeActivity::describe).collect(Collectors.toList()));
                AudioRecord record = new AudioRecord.Builder()
                        .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                        .setAudioFormat(format).build();
                try {
                    record.addOnRoutingChangedListener(listener, main);
                    AudioTrack track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            .setAudioFormat(new AudioFormat.Builder(format)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                            .setTransferMode(AudioTrack.MODE_STREAM).build();
                    try {
                        track.addOnRoutingChangedListener(listener, main);
                        Log.i(TAG, "uid=" + android.os.Process.myUid() + " record session="
                                + record.getAudioSessionId() + " track session=" + track.getAudioSessionId());
                        record.startRecording();
                        if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                            throw new IllegalStateException("AudioRecord did not start");
                        }
                        track.play();
                        observe(manager, record, track);
                    } finally {
                        track.removeOnRoutingChangedListener(listener);
                        track.release();
                    }
                } finally {
                    record.removeOnRoutingChangedListener(listener);
                    record.release();
                }
            } catch (RuntimeException error) {
                Log.e(TAG, "Probe failed", error);
                runOnUiThread(() -> {
                    if (session == this) status.setText(R.string.probe_failed);
                });
            } finally {
                // This probe never calls setCommunicationDevice, so it owns no device to clear.
                manager.setMode(AudioManager.MODE_NORMAL);
                Log.i(TAG, "Released probe streams and mode request. Current mode=" + manager.getMode());
            }
        }

        private void observe(AudioManager manager, AudioRecord record, AudioTrack track) {
            short[] mic = new short[SAMPLE_RATE / 100];
            short[] playback = new short[mic.length];
            int played = 0;
            int written = playback.length;
            int peak = 0;
            long nextReport = 0;
            while (!stopped) {
                int count = record.read(mic, 0, mic.length, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IllegalStateException("AudioRecord.read returned " + count);
                for (int i = 0; i < count; i++) peak = Math.max(peak, Math.abs(mic[i]));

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
                    String snapshot = describeRoute("AudioRecord", record)
                            + "\n" + describeRoute("AudioTrack", track)
                            + "\nisBluetoothScoOn=" + manager.isBluetoothScoOn()
                            + "\nMode=" + manager.getMode()
                            + "\nCommunication device=" + describe(manager.getCommunicationDevice())
                            + "\nMic peak=" + (100 * peak / 32768) + "%";
                    Log.i(TAG, snapshot.replace('\n', ' '));
                    runOnUiThread(() -> {
                        if (session == this) status.setText(snapshot);
                    });
                    peak = 0;
                    nextReport = now + 250;
                }
                SystemClock.sleep(5);
            }
        }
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

    private static String describeRoute(String label, AudioRouting routing) {
        return label + "=" + describe(routing.getRoutedDevice()) + "\n  Routed devices="
                + routing.getRoutedDevices().stream().map(AudioRoutingProbeActivity::describe)
                .collect(Collectors.toList());
    }

    private static String describe(AudioDeviceInfo device) {
        if (device == null) return "none";
        int type = device.getType();
        return Diagnostics.INSTANCE.type(type) + " (type=" + type + ", id=" + device.getId()
                + ", " + device.getProductName() + ", address=" + device.getAddress() + ")";
    }
}
