package com.sana.assistant;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

public class SanaVoiceEngine {

    private static final String TAG = "SANA_ENGINE";

    private static final String WS_URL =
            "ws://127.0.0.1:8000/ws/live";

    private static final int INPUT_RATE = 16000;
    private static final int OUTPUT_RATE = 24000;

    private static final long ECHO_GUARD_MS = 600;
    private static final long WAKE_GUARD_MS = 1000;
    private static final int MAX_TURN_BYTES =
            16 * 1024 * 1024;

    private static final int INITIAL_BYTES =
            24000 * 2 * 250 / 1000;

    private static final int RECOVERY_BYTES =
            24000 * 2 * 450 / 1000;

    private static final byte[] END = new byte[0];

    private final Context context;

    // SANA_MEDIA_AWARENESS_V1
    private final SanaAudioIntelligence audioIntelligence;
    private final SanaEngineListener listener;

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    private final DeviceController deviceController;
    private final SanaAgent sanaAgent;

    private final OkHttpClient client;

    private volatile WebSocket webSocket;

    private WakeWordManager wakeManager;

    private boolean enabled = false;
    private boolean switching = false;
    private boolean destroyed = false;
    private boolean cleaningAudio = false;

    private Runnable shutdownCompletion;

    private volatile boolean running = false;
    private volatile boolean ready = false;

    private volatile boolean assistantSpeaking = false;

    private volatile long lastAssistantAudioTime = 0;
    private volatile long microphoneReadyTime = 0;
    private AudioRecord microphone;
    private AudioTrack speaker;
    private AcousticEchoCanceler echoCanceler;

    private Thread microphoneThread;
    private Thread playbackThread;

    private AudioTurn currentTurn;

    private int pendingPlayback = 0;

    // VOICE_STANDBY_V1
    private boolean standbyAfterPlayback = false;

    private LinkedBlockingQueue<AudioTurn> audioQueue =
            new LinkedBlockingQueue<>(4);

    private static final class AudioTurn {

        final LinkedBlockingQueue<byte[]> chunks =
                new LinkedBlockingQueue<>();

        final long firstAudio =
                SystemClock.elapsedRealtime();

        volatile boolean cancelled;

        int bytes;
    }

    // CONSTRUCTOR

    public SanaVoiceEngine(
            Context context,
            SanaEngineListener listener) {

        this.context = context;
        audioIntelligence = new SanaAudioIntelligence(context);
        this.listener = listener;

        deviceController =
                new DeviceController(context);
        sanaAgent = new SanaAgent(deviceController);

        client = new OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
    }

    private void runOnMain(Runnable action) {

        handler.post(action);
    }

    private void publishStatus(String status) {

        Log.d(TAG, status);

        listener.onStatusChanged(status);
    }

    public boolean isRunning() {

        return running || switching || cleaningAudio;
    }

    // START ENGINE

    public void start() {

        if (enabled || destroyed) return;

        if (context.checkSelfPermission(
                Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {

            publishStatus("Microphone permission required");

            return;
        }

        enabled = true;

        publishStatus("Starting SANA...");

        startWakeStandby();
    }

    // WAKE WORD ENGINE

    private void startWakeStandby() {

        if (!enabled ||
                destroyed ||
                running ||
                switching ||
                cleaningAudio ||
                wakeManager != null) {

            return;
        }

        wakeManager = new WakeWordManager(
                context,
                new WakeWordManager.WakeWordListener() {

                    @Override
                    public void onWakeWordDetected() {

                        if (enabled &&
                                !destroyed &&
                                !running) {

                            Log.d(TAG, "Hey SANA detected");

                            startConversation();
                        }
                    }

                    @Override
                    public void onStatusChanged(String status) {

                        if (enabled &&
                                !running &&
                                !switching) {

                            publishStatus(status);
                        }
                    }

                    @Override
                    public void onError(String error) {

                        if (enabled && !destroyed) {

                            publishStatus(
                                    "Wake word error: " + error);

                            if (wakeManager != null) {

                                wakeManager.release();

                                wakeManager = null;
                            }
                        }
                    }
                }
        );

        wakeManager.initialize();
    }

    // START CONVERSATION

    public void startConversation() {

        if (!enabled ||
                destroyed ||
                running ||
                switching ||
                cleaningAudio) {

            return;
        }

        if (wakeManager != null) {

            switching = true;

            listener.onConversationStateChanged(true);

            publishStatus("Preparing SANA...");

            WakeWordManager old = wakeManager;

            old.stopAndThen(() -> {

                old.release();

                if (wakeManager == old) {

                    wakeManager = null;
                }

                switching = false;

                if (destroyed) {

                    finishShutdown();

                } else if (enabled) {

                    connectConversation();
                }
            });

            return;
        }

        connectConversation();
    }

    // GEMINI LIVE WEBSOCKET

    private static final int MAX_RECONNECT_ATTEMPTS = 3;

    private int reconnectAttempts = 0;
    private int recoveryGeneration = 0;
    private boolean recoveryRequested = false;
    private long connectionStartedAt = 0;

    private void recoverConnection(WebSocket socket) {

        if (socket != webSocket ||
                !enabled || destroyed || !running) {
            return;
        }

        long connectedFor =
                SystemClock.elapsedRealtime()
                - connectionStartedAt;

        if (ready && connectedFor >= 60000) {
            reconnectAttempts = 0;
        }

        stopConversation();

        if (!enabled || destroyed || !cleaningAudio) {
            return;
        }

        recoveryRequested = true;

        Log.w(TAG, "Automatic recovery requested");
    }

    private void scheduleConnectionRecovery() {

        recoveryRequested = false;

        if (!enabled || destroyed) {
            return;
        }

        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {

            reconnectAttempts = 0;

            Log.w(TAG, "Recovery limit reached");

            startWakeStandby();

            return;
        }

        reconnectAttempts++;

        final int generation = ++recoveryGeneration;

        long delay = reconnectAttempts * 2000L;

        publishStatus(
                "Reconnecting SANA... "
                + reconnectAttempts + "/"
                + MAX_RECONNECT_ATTEMPTS
        );

        Log.d(TAG,
                "Recovery attempt: " + reconnectAttempts);

        new android.os.Handler(
                android.os.Looper.getMainLooper()
        ).postDelayed(() -> {

            if (generation != recoveryGeneration ||
                    !enabled || destroyed ||
                    running || cleaningAudio || switching) {
                return;
            }

            connectConversation();

        }, delay);
    }

    private void connectConversation() {
        sanaAgent.cancelTask();


        if (!enabled ||
                destroyed ||
                running ||
                cleaningAudio) {

            return;
        }

        if (context.checkSelfPermission(
                Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {

            publishStatus("Microphone permission required");

            listener.onConversationStateChanged(false);

            return;
        }

        recoveryRequested = false;
        recoveryGeneration++;

        connectionStartedAt =
                SystemClock.elapsedRealtime();

        running = true;
        ready = false;
        assistantSpeaking = false;

        lastAssistantAudioTime =
                SystemClock.elapsedRealtime();

        currentTurn = null;

        pendingPlayback = 0;
        standbyAfterPlayback = false;

        audioQueue = new LinkedBlockingQueue<>(4);

        publishStatus("Connecting to SANA...");

        listener.onConversationStateChanged(true);

        listener.onUserTextChanged("You: Waiting...");

        listener.onResponseTextChanged(
                "SANA: Connecting...");

        Request request = new Request.Builder()
                .url(WS_URL)
                .build();

        webSocket = client.newWebSocket(
                request,
                new WebSocketListener() {

                    @Override
                    public void onOpen(
                            WebSocket socket,
                            Response response) {

                        runOnMain(() -> {

                            if (active(socket)) {

                                publishStatus(
                                        "Connecting to Gemini Live...");
                            }
                        });
                    }

                    @Override
                    public void onMessage(
                            WebSocket socket,
                            String text) {

                        runOnMain(() -> {

                            if (active(socket)) {

                                handleMessage(text);
                            }
                        });
                    }

                    @Override
                    public void onMessage(
                            WebSocket socket,
                            ByteString bytes) {

                        runOnMain(() -> {

                            if (!active(socket) || !ready) {

                                return;
                            }

                            receiveAudio(bytes.toByteArray());
                        });
                    }

                    @Override
                    public void onFailure(
                            WebSocket socket,
                            Throwable error,
                            Response response) {

                        Log.e(TAG, "WebSocket failure", error);

                        runOnMain(() -> {

                            if (socket == webSocket) {

                                recoverConnection(socket);
                            }
                        });
                    }

                    @Override
                    public void onClosing(
                            WebSocket socket,
                            int code,
                            String reason) {

                        socket.close(code, null);
                    }

                    @Override
                    public void onClosed(
                            WebSocket socket,
                            int code,
                            String reason) {

                        runOnMain(() -> {

                            if (socket == webSocket) {

                                recoverConnection(socket);
                            }
                        });
                    }
                }
        );
    }

    private boolean active(WebSocket socket) {

        return running &&
                socket != null &&
                socket == webSocket;
    }

    // RECEIVE RESPONSE AUDIO

    private void receiveAudio(byte[] data) {

        if (data.length == 0) return;

        if (currentTurn == null) {

            currentTurn = new AudioTurn();

            assistantSpeaking = true;

            pendingPlayback++;

            if (!audioQueue.offer(currentTurn)) {

                stopConversation();

                publishStatus("Audio queue full");

                return;
            }

            publishStatus("SANA is preparing response...");
        }

        if (data.length >
                MAX_TURN_BYTES - currentTurn.bytes) {

            stopConversation();

            publishStatus("Response audio too large");

            return;
        }

        currentTurn.bytes += data.length;

        currentTurn.chunks.offer(data);
    }

    // HANDLE BACKEND MESSAGES

    private void handleMessage(String message) {

        try {

            JSONObject json = new JSONObject(message);

            String type = json.optString("type");

            Log.d(TAG, "Server message: " + type);

            switch (type) {

                case "device_action":

                    handleDeviceAction(json);

                    break;

                case "status":

                    if (!ready) {

                        initializeAudio();

                        ready = true;

                        publishStatus("Preparing microphone...");

                        listener.onUserTextChanged(
                                "You: Please wait");

                        listener.onResponseTextChanged(
                                "SANA: Getting ready...");

                        startMicrophone();

                        startPlayback();
                    }

                    break;

                case "transcription":

                    String userMessage =
                            json.optString("user", "");

                    String assistantMessage =
                            json.optString("assistant", "");

                    if (!userMessage.isEmpty()) {

                        listener.onUserTextChanged(
                                "You: " + userMessage);
                    }

                    if (!assistantMessage.isEmpty()) {

                        listener.onResponseTextChanged(
                                "SANA: " + assistantMessage);
                    }

                    break;

                case "interrupted":

                    standbyAfterPlayback = false;

                    if (currentTurn != null) {

                        currentTurn.cancelled = true;

                        currentTurn.chunks.offer(END);

                        currentTurn = null;
                    }

                    resumeListeningIfIdle();

                    break;

                case "turn_complete":

                    if (json.optBoolean("enter_standby", false)) {
                        Log.i(TAG, "VOICE STANDBY: Immediate stop");
                        stopConversation();
                        break;
                    }

                    if (currentTurn != null) {

                        currentTurn.chunks.offer(END);

                        currentTurn = null;
                    }

                    resumeListeningIfIdle();

                    break;

                case "error":

                    String error = json.optString(
                            "message", "Unknown error");

                    stopConversation();

                    publishStatus("SANA Live error");

                    listener.onResponseTextChanged(error);

                    break;
            }

        } catch (Exception e) {

            Log.e(TAG, "Backend message error", e);

            stopConversation();

            listener.onResponseTextChanged(
                    "Error: " + e.getMessage());
        }
    }

    // AI DEVICE CONTROL

    private JSONObject handleAgentAction(
            String action,
            JSONObject arguments
    ) {
        try {
            switch (action) {

                case "agent_start_task":
                    if (arguments.length() != 1
                            || !(arguments.opt("goal") instanceof String)) {
                        return deviceError("Invalid task arguments");
                    }

                    return sanaAgent.startTask(
                            arguments.getString("goal")
                    );

                case "agent_execute_step":

                    if (arguments.length() != 2
                            || !(arguments.opt("task_id")
                                instanceof String)
                            || !(arguments.opt("direction")
                                instanceof String)) {

                        return deviceError(
                                "Invalid execution arguments"
                        );
                    }

                    return sanaAgent.executeStep(
                            arguments.getString("task_id"),
                            arguments.getString("direction")
                    );

                case "agent_get_status":
                    if (arguments.length() != 0) {
                        return deviceError("Unexpected arguments");
                    }

                    return sanaAgent.getTaskStatus();

                case "agent_cancel_task":
                    if (arguments.length() != 0) {
                        return deviceError("Unexpected arguments");
                    }

                    sanaAgent.cancelTask();

                    JSONObject response = new JSONObject();
                    response.put("success", true);
                    response.put("message", "Task cancelled");

                    return response;

                default:
                    return deviceError("Unsupported agent action");
            }

        } catch (Exception e) {
            return deviceError("Agent operation failed");
        }
    }

    private boolean isRemoteActionAllowed(String action) {

        switch (action) {

            case "get_battery":
            case "get_current_time":
            case "get_current_date":
            case "get_battery_temperature":
            case "get_charging_status":
            case "get_storage":
            case "get_volume":
            case "get_brightness":
            case "close_app":
            case "open_app":

                return true;

            default:

                return false;
        }
    }

    private void handleDeviceAction(JSONObject json) {

        WebSocket socket = webSocket;

        if (!enabled ||
                destroyed ||
                !running ||
                !ready ||
                socket == null) {

            return;
        }

        String requestId =
                json.optString("request_id", "");

        String action =
                json.optString("action", "");

        if (requestId.isEmpty()) return;

        JSONObject result;

        try {

            JSONObject arguments =
                    json.optJSONObject("arguments");

            if (arguments == null) {

                arguments = new JSONObject();
            }




            if ("play_media".equals(action)) {

                JSONObject mediaResult =
                        deviceController.execute(
                                action, arguments
                        );

                sendDeviceResult(
                        socket, requestId, mediaResult
                );

                return;
            }

            if ("agent_observe_screen".equals(action)) {

                if (arguments.length() != 1
                        || !(arguments.opt("task_id") instanceof String)) {
                    sendDeviceResult(socket, requestId,
                            deviceError("Invalid observation arguments"));
                    return;
                }

                sanaAgent.observeScreen(
                        arguments.getString("task_id"),
                        response -> sendDeviceResult(
                                socket, requestId, response)
                );

                return;
            }


            // SANA_SEQUENCE_ROUTING_V1
            if ("agent_approve_sequence".equals(action)) {

                if (arguments.length() != 3
                        || !(arguments.opt("task_id") instanceof String)
                        || !(arguments.opt("package_name") instanceof String)
                        || !(arguments.opt("actions")
                                instanceof org.json.JSONArray)) {

                    sendDeviceResult(
                            socket,
                            requestId,
                            deviceError("Invalid sequence arguments")
                    );

                    return;
                }

                String taskId =
                        arguments.getString("task_id");

                String packageName =
                        arguments.getString("package_name");

                org.json.JSONArray actions =
                        arguments.getJSONArray("actions");

                if (taskId.length() != 36
                        || packageName.trim().isEmpty()
                        || packageName.length() > 250
                        || actions.length() == 0
                        || actions.length() > 15) {

                    sendDeviceResult(
                            socket,
                            requestId,
                            deviceError("Invalid sequence scope")
                    );

                    return;
                }

                try {
                    java.util.UUID.fromString(taskId);
                } catch (IllegalArgumentException e) {
                    sendDeviceResult(
                            socket,
                            requestId,
                            deviceError("Invalid task identifier")
                    );
                    return;
                }

                sanaAgent.requestSequenceApproval(
                        taskId,
                        packageName,
                        actions,
                        response -> sendDeviceResult(
                                socket,
                                requestId,
                                response
                        )
                );

                return;
            }

            if ("agent_screen_step".equals(action)) {

                String operation =
                        arguments.optString("operation", "");

                boolean typing =
                        "type_text".equals(operation);

                if ((!typing &&
                        !"click_element".equals(operation))
                        || arguments.length() != (typing ? 5 : 4)
                        || !(arguments.opt("task_id") instanceof String)
                        || !(arguments.opt("package_name") instanceof String)
                        || !(arguments.opt("target") instanceof String)
                        || (typing &&
                            !(arguments.opt("text") instanceof String))) {

                    sendDeviceResult(socket, requestId,
                            deviceError("Invalid screen arguments"));
                    return;
                }

                sanaAgent.executeApprovedStep(
                        arguments.getString("task_id"),
                        arguments.getString("package_name"),
                        operation,
                        arguments.getString("target"),
                        typing ? arguments.getString("text") : null,
                        response -> sendDeviceResult(
                                socket, requestId, response
                        )
                );

                return;
            }

            if ("agent_start_task".equals(action)
                    || "agent_execute_step".equals(action)
                    || "agent_get_status".equals(action)
                    || "agent_cancel_task".equals(action)) {

                JSONObject agentResult =
                        handleAgentAction(action, arguments);

                sendDeviceResult(
                        socket,
                        requestId,
                        agentResult
                );

                return;
            }

            if (!isRemoteActionAllowed(action)) {

                result = deviceError(
                        "Remote action is not currently authorized"
                );

            } else {

            Log.d(TAG, "Device action: " + action);

            switch (action) {

                case "get_battery":
                case "get_current_time":
                case "get_current_date":
                case "get_battery_temperature":
                case "get_charging_status":
                case "get_storage":
                case "get_volume":
                case "get_brightness":

                    if (arguments.length() != 0) {

                        result = deviceError(
                                "This function requires no arguments"
                        );

                        break;
                    }

                    result = deviceController.execute(
                            action, arguments
                    );

                    break;

                case "set_volume":
                case "set_brightness":

                    Object percentage =
                            arguments.opt("percentage");

                    if (!(percentage instanceof Number)) {

                        result = deviceError(
                                "Percentage must be a number");

                        break;
                    }

                    double value =
                            ((Number) percentage).doubleValue();

                    if (value < 0 ||
                            value > 100 ||
                            value != Math.floor(value)) {

                        result = deviceError(
                                "Percentage must be an integer from 0 to 100");

                        break;
                    }

                    result = deviceController.execute(
                            action, arguments);

                    break;

                case "adjust_volume":

                    String direction =
                            arguments.optString("direction", "");

                    if (!"up".equals(direction) &&
                            !"down".equals(direction)) {

                        result = deviceError(
                                "Invalid volume direction");

                        break;
                    }

                    result = deviceController.execute(
                            action, arguments);

                    break;

                case "set_flashlight":

                    if (!(arguments.opt("enabled")
                            instanceof Boolean)) {

                        result = deviceError(
                                "Flashlight state must be true or false");

                        break;
                    }

                    if (context.checkSelfPermission(
                            Manifest.permission.CAMERA)
                            != PackageManager.PERMISSION_GRANTED) {

                        result = deviceError(
                                "Camera permission required. Enable it in Android app settings.");

                        break;
                    }

                    result = deviceController.execute(
                            action, arguments);

                    break;

                case "close_app": {

                    result = deviceController.execute(
                            "close_app", arguments);

                    if (result.optBoolean("success", false)) {

                        final JSONObject pending = result;

                        new Thread(() -> {

                            JSONObject verified =
                                    deviceController
                                            .verifyApplicationClose(pending);

                            runOnMain(() -> sendDeviceResult(
                                    socket, requestId, verified));

                        }, "SANA-CloseVerification").start();

                        return;
                    }

                    break;
                }

                case "open_app": {

                    Object requestedApp =
                            arguments.opt("app_name");

                    if (!(requestedApp instanceof String)) {

                        result = deviceError(
                                "Application name must be a string"
                        );

                        break;
                    }

                    String appName =
                            ((String) requestedApp).trim();

                    if (appName.isEmpty() ||
                            appName.length() > 100 ||
                            arguments.length() != 1) {

                        result = deviceError(
                                "Invalid application arguments"
                        );

                        break;
                    }

                    JSONObject launchArguments =
                            new JSONObject();

                    launchArguments.put(
                            "app_name", appName
                    );

                    result = deviceController.execute(
                            "open_app",
                            launchArguments
                    );

                    if (result.optBoolean("success", false)
                            && result.optBoolean(
                                    "launch_requested", false
                            )) {

                        final JSONObject launchResult = result;

                        new Thread(() -> {

                            JSONObject verifiedResult =
                                    deviceController
                                            .verifyApplicationLaunch(
                                                    launchResult
                                            );

                            runOnMain(() -> {

                                sendDeviceResult(
                                        socket,
                                        requestId,
                                        verifiedResult
                                );
                            });

                        }, "SANA-AppVerification").start();

                        return;
                    }

                    break;
                }

                default:

                    result = deviceError(
                            "Unsupported device action");

                    break;
            }

            }

        } catch (Exception e) {

            Log.e(TAG, "Device execution failed");

            result = deviceError("Device action failed");
        }

        sendDeviceResult(socket, requestId, result);
    }

    private void sendDeviceResult(
            WebSocket socket,
            String requestId,
            JSONObject result
    ) {

        if (!active(socket)) {
            return;
        }

        try {

            JSONObject response = new JSONObject();

            response.put("type", "device_result");

            response.put("request_id", requestId);

            response.put("result", result);

            if (active(socket)) {

                socket.send(response.toString());

                Log.d(
                        TAG,
                        "Device response sent. Success: "
                                + result.optBoolean("success", false)
                );
            }

        } catch (Exception e) {

            Log.e(TAG, "Device result failed", e);
        }
    }

    private JSONObject deviceError(String message) {

        JSONObject result = new JSONObject();

        try {

            result.put("success", false);

            result.put("message", message);

        } catch (Exception ignored) {
        }

        return result;
    }

    // INITIALIZE AUDIO

    private void initializeAudio() {

        if (context.checkSelfPermission(
                Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {

            throw new SecurityException(
                    "Microphone permission missing");
        }

        int inputBuffer = AudioRecord.getMinBufferSize(
                INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );

        int outputBuffer = AudioTrack.getMinBufferSize(
                OUTPUT_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
        );

        if (inputBuffer <= 0 || outputBuffer <= 0) {

            throw new IllegalStateException(
                    "Audio format not supported");
        }

        microphone = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(inputBuffer * 2, 4096)
        );

        if (microphone.getState() !=
                AudioRecord.STATE_INITIALIZED) {

            throw new IllegalStateException(
                    "Microphone initialization failed");
        }

        if (AcousticEchoCanceler.isAvailable()) {

            echoCanceler = AcousticEchoCanceler.create(
                    microphone.getAudioSessionId());

            if (echoCanceler != null) {

                echoCanceler.setEnabled(true);
            }
        }

        speaker = new AudioTrack.Builder()

                .setAudioAttributes(
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(
                                        AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                )

                .setAudioFormat(
                        new AudioFormat.Builder()
                                .setSampleRate(OUTPUT_RATE)
                                .setChannelMask(
                                        AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(
                                        AudioFormat.ENCODING_PCM_16BIT)
                                .build()
                )

                .setBufferSizeInBytes(
                        Math.max(
                                outputBuffer * 2,
                                OUTPUT_RATE / 2
                        )
                )

                .setTransferMode(AudioTrack.MODE_STREAM)

                .build();

        if (speaker.getState() !=
                AudioTrack.STATE_INITIALIZED) {

            throw new IllegalStateException(
                    "Speaker initialization failed");
        }

        speaker.setVolume(1.0f);

        if (android.os.Build.VERSION.SDK_INT >= 31) {

            speaker.setStartThresholdInFrames(
                    Math.min(
                            speaker.getBufferSizeInFrames(),
                            OUTPUT_RATE / 10
                    )
            );
        }
    }

    // MICROPHONE STREAMING

    private void startMicrophone() {

        final AudioRecord recorder = microphone;
        final WebSocket socket = webSocket;

        recorder.startRecording();

        if (recorder.getRecordingState() !=
                AudioRecord.RECORDSTATE_RECORDING) {

            throw new IllegalStateException(
                    "Microphone did not start");
        }

        microphoneReadyTime =
                SystemClock.elapsedRealtime() + WAKE_GUARD_MS;

        publishStatus("Preparing microphone...");

        microphoneThread = new Thread(() -> {

            byte[] buffer = new byte[2048];

            long lastMediaCheck = 0;
            Boolean previousMediaState = null;

            boolean listeningAnnounced = false;

            try {

                while (active(socket) && ready) {

                    int size = recorder.read(
                            buffer, 0, buffer.length);

                    if (size > 0) {

                        long now =
                                SystemClock.elapsedRealtime();

                        // Ignore initial wake word audio
                        if (now < microphoneReadyTime) {
                            continue;
                        }

                        if (!listeningAnnounced) {

                            listeningAnnounced = true;

                            Log.d(TAG, "Wake audio guard completed");

                            runOnMain(() -> {

                                if (active(socket)) {

                                    publishStatus(
                                            "SANA is listening...");

                                    listener.onUserTextChanged(
                                            "You: Speak now");

                                    listener.onResponseTextChanged(
                                            "SANA: I'm listening");
                                }
                            });
                        }

                        // Prevent speaker feedback
                        if (assistantSpeaking ||
                                now - lastAssistantAudioTime
                                        < ECHO_GUARD_MS) {

                            continue;
                        }

                        if (now - lastMediaCheck >= 500) {

                            lastMediaCheck = now;

                            try {
                                boolean mediaActive =
                                        audioIntelligence.isMediaPlaybackActive();

                                if (previousMediaState == null ||
                                        previousMediaState != mediaActive) {

                                    Log.i(TAG,
                                            "MEDIA AWARENESS: " +
                                            (mediaActive
                                                    ? "PLAYBACK ACTIVE"
                                                    : "PLAYBACK INACTIVE"));

                                    previousMediaState = mediaActive;
                                }

                            } catch (Exception e) {
                                Log.w(TAG, "Media detection unavailable", e);
                            }
                        }

                        boolean sent = socket.send(
                                ByteString.of(buffer, 0, size));

                        if (!sent) break;

                    } else if (size < 0) {

                        Log.e(TAG, "Microphone read: " + size);

                        break;
                    }
                }

            } catch (Exception e) {

                Log.e(TAG, "Microphone streaming error", e);
            }

            runOnMain(() -> {

                if (active(socket)) {

                    stopConversation();

                    publishStatus(
                            "Microphone streaming stopped");
                }
            });

        }, "SANA-Microphone");

        microphoneThread.start();
    }

    // RESUME LISTENING

    private void resumeListeningIfIdle() {

        if (pendingPlayback == 0 &&
                currentTurn == null) {

            if (standbyAfterPlayback) {
                standbyAfterPlayback = false;

                Log.i(TAG, "VOICE STANDBY: Playback completed");

                stopConversation();
                return;
            }

            lastAssistantAudioTime =
                    SystemClock.elapsedRealtime();

            assistantSpeaking = false;

            publishStatus("SANA is listening...");
        }
    }

    // AUDIO V2 STREAMING PLAYBACK

    private void startPlayback() {

        final AudioTrack track = speaker;

        final WebSocket socket = webSocket;

        final LinkedBlockingQueue<AudioTurn> sessionQueue =
                audioQueue;

        playbackThread = new Thread(() -> {

            try {

                while (active(socket)) {

                    AudioTurn turn = sessionQueue.take();

                    ByteArrayOutputStream buffer =
                            new ByteArrayOutputStream();

                    boolean ended = false;
                    boolean playing = false;
                    boolean started = false;

                    long writtenBytes = 0;

                    int target = INITIAL_BYTES;

                    long lastPacket =
                            SystemClock.elapsedRealtime();

                    while (active(socket) &&
                            !turn.cancelled) {

                        byte[] chunk = turn.chunks.poll(
                                20, TimeUnit.MILLISECONDS);

                        if (chunk == END) {

                            ended = true;

                        } else if (chunk != null) {

                            buffer.write(
                                    chunk, 0, chunk.length);

                            lastPacket =
                                    SystemClock.elapsedRealtime();
                        }

                        if (!ended &&
                                SystemClock.elapsedRealtime()
                                        - lastPacket > 15000) {

                            throw new IllegalStateException(
                                    "Audio response timed out");
                        }

                        long played =
                                Integer.toUnsignedLong(
                                        track.getPlaybackHeadPosition()
                                ) * 2L;

                        long queued = Math.max(
                                0, writtenBytes - played);

                        if (playing &&
                                !ended &&
                                queued == 0 &&
                                buffer.size() < INITIAL_BYTES) {

                            track.pause();

                            playing = false;

                            target = RECOVERY_BYTES;
                        }

                        if (!playing &&
                                (buffer.size() + queued >= target
                                        || ended)) {

                            byte[] data = buffer.toByteArray();

                            int count = data.length & ~1;

                            int n = count == 0
                                    ? 0
                                    : track.write(
                                    data,
                                    0,
                                    count,
                                    AudioTrack.WRITE_NON_BLOCKING
                            );

                            if (n < 0) {

                                throw new IllegalStateException(
                                        "Audio prime failed: " + n);
                            }

                            writtenBytes += n;

                            buffer.reset();

                            buffer.write(
                                    data, n, data.length - n);

                            if (writtenBytes > played) {

                                track.play();

                                playing = true;

                                if (!started) {

                                    started = true;

                                    Log.d(
                                            TAG,
                                            "First audio latency: " +
                                                    (SystemClock.elapsedRealtime()
                                                            - turn.firstAudio)
                                    );

                                    runOnMain(() -> {

                                        if (active(socket)) {

                                            publishStatus(
                                                    "SANA is speaking...");
                                        }
                                    });
                                }
                            }
                        }

                        if (playing && buffer.size() >= 2) {

                            byte[] data = buffer.toByteArray();

                            int n = track.write(
                                    data,
                                    0,
                                    data.length & ~1,
                                    AudioTrack.WRITE_NON_BLOCKING
                            );

                            if (n < 0) {

                                throw new IllegalStateException(
                                        "Audio write failed: " + n);
                            }

                            writtenBytes += n;

                            buffer.reset();

                            buffer.write(
                                    data, n, data.length - n);
                        }

                        if (ended && buffer.size() == 1) {

                            throw new IllegalStateException(
                                    "Invalid PCM length");
                        }

                        if (ended &&
                                buffer.size() == 0 &&
                                Integer.toUnsignedLong(
                                        track.getPlaybackHeadPosition()
                                ) * 2L >= writtenBytes) {

                            break;
                        }

                        if (ended &&
                                SystemClock.elapsedRealtime()
                                        - lastPacket >
                                        15000 +
                                                writtenBytes * 1000L /
                                                        (OUTPUT_RATE * 2L)) {

                            throw new IllegalStateException(
                                    "Playback drain timed out");
                        }
                    }

                    if (!active(socket)) break;

                    track.pause();

                    track.flush();

                    track.stop();

                    runOnMain(() -> {

                        if (active(socket)) {

                            pendingPlayback--;

                            resumeListeningIfIdle();
                        }
                    });
                }

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

            } catch (Exception e) {

                Log.e(TAG, "Playback error", e);

                runOnMain(() -> {

                    if (active(socket)) {

                        stopConversation();

                        publishStatus(
                                "Playback error: " + e.getMessage());
                    }
                });
            }

        }, "SANA-Playback");

        playbackThread.start();
    }

    // STOP CONVERSATION

    public void stopConversation() {

        recoveryRequested = false;
        recoveryGeneration++;
        sanaAgent.cancelTask();


        if (switching || cleaningAudio) return;

        if (!running) {

            if (enabled && !destroyed) {

                startWakeStandby();
            }

            return;
        }

        running = false;
        ready = false;
        cleaningAudio = true;

        WebSocket socket = webSocket;

        webSocket = null;

        if (socket != null) {

            socket.cancel();
        }

        AudioRecord oldMic = microphone;
        AudioTrack oldSpeaker = speaker;
        AcousticEchoCanceler oldEcho = echoCanceler;

        Thread oldMicThread = microphoneThread;
        Thread oldPlaybackThread = playbackThread;

        microphone = null;
        speaker = null;
        echoCanceler = null;

        microphoneThread = null;
        playbackThread = null;

        if (oldMic != null) {

            try {

                oldMic.stop();

            } catch (Exception ignored) {
            }
        }

        if (oldMicThread != null) {

            oldMicThread.interrupt();
        }

        if (oldPlaybackThread != null) {

            oldPlaybackThread.interrupt();
        }

        if (currentTurn != null) {

            currentTurn.cancelled = true;

            currentTurn.chunks.offer(END);
        }

        audioQueue.clear();

        currentTurn = null;

        pendingPlayback = 0;
        standbyAfterPlayback = false;

        assistantSpeaking = false;

        lastAssistantAudioTime = 0;

        publishStatus("Releasing audio...");

        new Thread(() -> {

            joinAudioThread(oldMicThread);

            joinAudioThread(oldPlaybackThread);

            if (oldEcho != null) {

                try {

                    oldEcho.release();

                } catch (Exception ignored) {
                }
            }

            if (oldMic != null) {

                try {

                    oldMic.release();

                } catch (Exception ignored) {
                }
            }

            if (oldSpeaker != null) {

                try {

                    oldSpeaker.pause();

                    oldSpeaker.flush();

                    oldSpeaker.release();

                } catch (Exception ignored) {
                }
            }

            runOnMain(() -> {

                cleaningAudio = false;

                listener.onConversationStateChanged(false);

                if (destroyed) {

                    finishShutdown();

                } else if (enabled) {

                    if (recoveryRequested) {

                        scheduleConnectionRecovery();

                    } else {

                        reconnectAttempts = 0;

                        startWakeStandby();
                    }
                }
            });

        }, "SANA-AudioCleanup").start();
    }

    private void joinAudioThread(Thread thread) {

        if (thread == null ||
                thread == Thread.currentThread()) {

            return;
        }

        boolean interrupted = false;

        while (thread.isAlive()) {

            try {

                thread.join();

            } catch (InterruptedException e) {

                interrupted = true;
            }
        }

        if (interrupted) {

            Thread.currentThread().interrupt();
        }
    }

    // COMPLETE ENGINE SHUTDOWN

    public void shutdown(Runnable completion) {

        if (destroyed) return;

        destroyed = true;
        enabled = false;

        recoveryRequested = false;
        recoveryGeneration++;
        reconnectAttempts = 0;

        shutdownCompletion = completion;

        if (running) {

            stopConversation();
        }

        if (switching || cleaningAudio) {

            return;
        }

        finishShutdown();
    }

    private void finishShutdown() {
        sanaAgent.cancelTask();


        if (!destroyed ||
                switching ||
                cleaningAudio ||
                shutdownCompletion == null) {

            return;
        }

        if (wakeManager != null) {

            WakeWordManager old = wakeManager;

            wakeManager = null;

            switching = true;

            old.stopAndThen(() -> {

                old.release();

                switching = false;

                finishShutdown();
            });

            return;
        }

        client.dispatcher().cancelAll();

        client.dispatcher()
                .executorService().shutdown();

        client.connectionPool().evictAll();

        listener.onConversationStateChanged(false);

        publishStatus("SANA stopped");

        Runnable completion = shutdownCompletion;

        shutdownCompletion = null;

        completion.run();
    }
}
