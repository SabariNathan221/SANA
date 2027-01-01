
package com.sana.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ActivityNotFoundException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.provider.AlarmClock;
import android.provider.Settings;

import org.json.JSONObject;

public class DeviceController {

    private final Context context;

    private final DeviceAwareness deviceAwareness;
    private final AppManager appManager;

    private final ScreenReader screenReader;

    private final ActionExecutor actionExecutor;

    private final TaskAuthorization taskAuthorization =
            new TaskAuthorization();
    public DeviceController(Context context) {

        this.context = context;

        this.deviceAwareness =
                new DeviceAwareness(context);

        this.appManager =
                new AppManager(context);

        this.screenReader = new ScreenReader();

        this.actionExecutor = new ActionExecutor();
    }

    private JSONObject result(
            boolean success,
            String message
    ) {
        JSONObject json = new JSONObject();

        try {
            json.put("success", success);
            json.put("message", message);
        } catch (Exception ignored) {
        }

        return json;
    }

    public JSONObject execute(
            String action,
            JSONObject args
    ) {
        try {
            String validationError =
                    validateScreenAction(action, args);

            if (validationError != null) {
                return result(false, validationError);
            }

            switch (action) {

                case "click_element":

                    return actionExecutor.clickElement(
                            args.getString("snapshot_id"),
                            args.getInt("element_id")
                    );

                case "long_click_element":

                    return actionExecutor.longClickElement(
                            args.getString("snapshot_id"),
                            args.getInt("element_id")
                    );

                case "type_text":

                    return actionExecutor.typeText(
                            args.getString("snapshot_id"),
                            args.getInt("element_id"),
                            args.getString("text")
                    );

                case "scroll_screen":

                    return actionExecutor.scrollScreen(
                            args.getString("snapshot_id"),
                            args.getInt("element_id"),
                            args.getString("direction")
                    );

                case "swipe_screen":

                    return actionExecutor.swipeScreen(
                            args.getString("direction")
                    );

                case "press_back":

                    return actionExecutor.pressBack();

                case "press_home":

                    return actionExecutor.pressHome();

                case "open_recents":

                    return actionExecutor.openRecents();

                case "open_notifications":

                    return actionExecutor.openNotifications();

                case "open_quick_settings":

                    return actionExecutor.openQuickSettings();

                case "get_current_screen":

                    if (args == null || args.length() != 0) {

                        return result(
                                false,
                                "Screen reading requires no arguments"
                        );
                    }

                    return screenReader.readCurrentScreen();

                case "get_battery":
                    return getBattery();

                case "get_current_time":
                case "get_current_date":
                case "get_battery_temperature":
                case "get_charging_status":
                case "get_storage":
                case "get_volume":
                case "get_brightness":

                    return deviceAwareness.execute(action);

                case "set_volume":
                    return setVolume(
                            args.getInt("percentage")
                    );

                case "adjust_volume":
                    return adjustVolume(
                            args.getString("direction")
                    );

                case "set_flashlight":
                    return setFlashlight(
                            args.getBoolean("enabled")
                    );

                case "set_brightness":
                    return setBrightness(
                            args.getInt("percentage")
                    );

                case "set_alarm":
                    return setAlarm(
                            args.getInt("hour"),
                            args.getInt("minute"),
                            args.optString("label", "SANA Alarm")
                    );


                case "play_media":

                    if (args.length() != 2
                            || !(args.opt("app_name") instanceof String)
                            || !(args.opt("query") instanceof String)) {

                        return result(false,
                                "Invalid media arguments");
                    }

                    return appManager.playMedia(
                            args.getString("app_name"),
                            args.getString("query")
                    );

                case "close_app": {

                    if (args == null || args.length() != 1
                            || !(args.opt("app_name") instanceof String)) {
                        return result(false, "Invalid application arguments");
                    }

                    String name = args.getString("app_name").trim();

                    if (name.isEmpty() || name.length() > 100) {
                        return result(false, "Invalid application name");
                    }

                    return appManager.requestApplicationClose(
                            name, actionExecutor);
                }

                case "open_app":


                    Object requestedApp = args.opt("app_name");

                    if (!(requestedApp instanceof String)) {
                        return result(
                                false,
                                "Valid application name is required"
                        );
                    }

                    String appName = ((String) requestedApp).trim();

                    if (appName.isEmpty() || appName.length() > 100) {
                        return result(
                                false,
                                "Invalid application name"
                        );
                    }

                    return appManager.openApplication(appName);

                default:
                    return result(
                            false,
                            "Unsupported device action"
                    );
            }

        } catch (Exception e) {
            return result(
                    false,
                    "Action failed: " + e.getMessage()
            );
        }
    }

    synchronized String authorizeLocalScreenTask(
            String snapshotId,
            java.util.Set<Integer> elementIds
    ) {

        taskAuthorization.revoke();

        if (snapshotId == null
                || elementIds == null
                || elementIds.isEmpty()
                || elementIds.size() > 20) {

            return null;
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {

                return null;
            }

            JSONObject filtered =
                    screenReader.createPrivacyFilteredSnapshot(
                            snapshotId
                    );

            if (!filtered.optBoolean("success", false)) {

                return null;
            }

            String packageName =
                    filtered.optString("package_name", "");

            if (packageName.isEmpty()
                    || !snapshotId.equals(
                            filtered.optString("snapshot_id")
                    )) {

                return null;
            }

            org.json.JSONArray elements =
                    filtered.optJSONArray("elements");

            if (elements == null) {

                return null;
            }

            java.util.Set<Integer> requestedIds =
                    new java.util.HashSet<>(elementIds);

            java.util.Set<Integer> eligibleIds =
                    new java.util.HashSet<>();

            for (int i = 0; i < elements.length(); i++) {

                JSONObject element =
                        elements.optJSONObject(i);

                if (element == null) {
                    continue;
                }

                int id = element.optInt("element_id", -1);

                if (id < 0 || !requestedIds.contains(id)) {
                    continue;
                }

                if (element.optBoolean("redacted", true)
                        || !element.optBoolean("enabled", false)) {

                    return null;
                }

                eligibleIds.add(id);
            }

            if (!eligibleIds.equals(requestedIds)) {

                return null;
            }

            JSONObject finalPrivacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!finalPrivacy.optBoolean("success", false)) {

                return null;
            }

            return taskAuthorization.authorizeLocalTask(
                    packageName,
                    snapshotId,
                    eligibleIds,
                    10000L
            );

        } catch (Exception e) {

            taskAuthorization.revoke();

            return null;
        }
    }

    public synchronized JSONObject exportAuthorizedScreen(
            String taskId,
            String packageName,
            String snapshotId
    ) {

        java.util.Set<Integer> permittedIds =
                taskAuthorization.consumeElements(
                        taskId,
                        packageName,
                        snapshotId
                );

        if (permittedIds.isEmpty()) {

            return result(
                    false,
                    "Valid local task authorization required"
            );
        }

        try {

            JSONObject filtered =
                    screenReader.createPrivacyFilteredSnapshot(
                            snapshotId
                    );

            if (!filtered.optBoolean("success", false)
                    || !packageName.equals(
                            filtered.optString("package_name")
                    )
                    || !snapshotId.equals(
                            filtered.optString("snapshot_id")
                    )) {

                return result(
                        false,
                        "Authorized screen is unavailable"
                );
            }

            org.json.JSONArray elements =
                    filtered.optJSONArray("elements");

            if (elements == null) {

                return result(
                        false,
                        "Screen elements unavailable"
                );
            }

            org.json.JSONArray selected =
                    new org.json.JSONArray();

            java.util.Set<Integer> foundIds =
                    new java.util.HashSet<>();

            for (int i = 0; i < elements.length(); i++) {

                JSONObject element =
                        elements.optJSONObject(i);

                if (element == null) {
                    continue;
                }

                int id = element.optInt("element_id", -1);

                if (!permittedIds.contains(id)) {
                    continue;
                }

                if (element.optBoolean("redacted", true)
                        || !element.optBoolean("enabled", false)) {

                    return result(
                            false,
                            "Protected or unavailable element"
                    );
                }

                JSONObject safeElement = new JSONObject();

                safeElement.put("element_id", id);

                safeElement.put(
                        "clickable",
                        element.optBoolean("clickable", false)
                );

                safeElement.put(
                        "editable",
                        element.optBoolean("editable", false)
                );

                safeElement.put(
                        "scrollable",
                        element.optBoolean("scrollable", false)
                );

                safeElement.put(
                        "selected",
                        element.optBoolean("selected", false)
                );

                safeElement.put(
                        "checked",
                        element.optBoolean("checked", false)
                );

                selected.put(safeElement);

                foundIds.add(id);
            }

            if (!foundIds.equals(permittedIds)) {

                return result(
                        false,
                        "Authorized elements are unavailable"
                );
            }

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {

                return result(
                        false,
                        "Screen privacy validation failed"
                );
            }

            JSONObject response = result(
                    true,
                    "Authorized local screen data prepared"
            );

            response.put("snapshot_id", snapshotId);

            response.put("element_count", selected.length());

            response.put("elements", selected);

            response.put("privacy_filtered", true);

            response.put("external_sharing_allowed", false);

            return response;

        } catch (Exception e) {

            return result(
                    false,
                    "Screen data preparation failed"
            );
        }
    }

    public synchronized void revokeTaskAuthorization() {

        taskAuthorization.revoke();

        ScreenReader.invalidateSnapshot();
    }

    public JSONObject verifyApplicationClose(JSONObject pending) {
        return appManager.verifyApplicationClose(pending);
    }

    public JSONObject verifyApplicationLaunch(
            JSONObject launchResult
    ) {

        return appManager.verifyApplicationLaunch(
                launchResult
        );
    }

    private String validateScreenAction(
            String action,
            JSONObject args
    ) {

        if (action == null || action.trim().isEmpty()) {
            return "Action name required";
        }

        switch (action) {

            case "click_element":
            case "long_click_element":

                return validateElementArguments(args, null);

            case "type_text":

                return validateElementArguments(args, "text");

            case "scroll_screen":

                return validateElementArguments(args, "direction");

            case "swipe_screen":

                String error = validateStringArgument(
                        args, "direction", 10, false
                );

                if (error != null) {
                    return error;
                }

                String direction =
                        args.optString("direction");

                boolean vertical =
                        "up".equalsIgnoreCase(direction)
                        || "down".equalsIgnoreCase(direction);

                boolean horizontal =
                        "left".equalsIgnoreCase(direction)
                        || "right".equalsIgnoreCase(direction);

                if ("scroll_screen".equals(action)) {

                    return vertical
                            ? null
                            : "Scroll direction must be up or down";
                }

                return vertical || horizontal
                        ? null
                        : "Invalid swipe direction";

            case "press_back":
            case "press_home":
            case "open_recents":
            case "open_notifications":
            case "open_quick_settings":
            case "get_current_screen":

                if (args == null || args.length() != 0) {
                    return "This action requires an empty argument object";
                }

                return null;

            default:

                // Existing device actions remain unchanged.
                return null;
        }
    }


    private String validateElementArguments(
            JSONObject args,
            String extraKey
    ) {

        int expectedCount = extraKey == null ? 2 : 3;

        if (args == null
                || args.length() != expectedCount) {

            return "Invalid element action arguments";
        }

        Object snapshotValue = args.opt("snapshot_id");

        if (!(snapshotValue instanceof String)) {

            return "Valid snapshot ID required";
        }

        String snapshotId = (String) snapshotValue;

        if (!snapshotId.matches(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-"
                + "[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                + "[0-9a-fA-F]{12}")) {

            return "Invalid snapshot ID format";
        }

        Object elementValue = args.opt("element_id");

        if (!(elementValue instanceof Integer)
                && !(elementValue instanceof Long)) {

            return "Element ID must be an integer";
        }

        long elementId =
                ((Number) elementValue).longValue();

        if (elementId < 0 || elementId > Integer.MAX_VALUE) {

            return "Invalid element ID";
        }

        if (extraKey == null) {

            return null;
        }

        Object extraValue = args.opt(extraKey);

        if (!(extraValue instanceof String)) {

            return "String argument required: " + extraKey;
        }

        String value = (String) extraValue;

        if ("text".equals(extraKey)) {

            return value.length() <= 500
                    ? null
                    : "Input text is too long";
        }

        if ("direction".equals(extraKey)) {

            return "up".equalsIgnoreCase(value)
                    || "down".equalsIgnoreCase(value)
                    ? null
                    : "Scroll direction must be up or down";
        }

        return "Unsupported element argument";
    }


    private String validateStringArgument(
            JSONObject args,
            String key,
            int maxLength,
            boolean allowEmpty
    ) {

        if (args == null || args.length() != 1) {
            return "Exactly one argument required: " + key;
        }

        Object value = args.opt(key);

        if (!(value instanceof String)) {
            return "String argument required: " + key;
        }

        String text = (String) value;

        if (text.length() > maxLength) {
            return "Argument too long: " + key;
        }

        if (!allowEmpty && text.trim().isEmpty()) {
            return "Empty argument: " + key;
        }

        return null;
    }


    private JSONObject getBattery() {

        Intent battery = context.registerReceiver(
                null,
                new IntentFilter(
                        Intent.ACTION_BATTERY_CHANGED
                )
        );

        if (battery == null) {
            return result(false, "Battery unavailable");
        }

        int level = battery.getIntExtra(
                BatteryManager.EXTRA_LEVEL, -1
        );

        int scale = battery.getIntExtra(
                BatteryManager.EXTRA_SCALE, -1
        );

        if (level < 0 || scale <= 0) {
            return result(false, "Battery unavailable");
        }

        int percentage = Math.round(
                level * 100f / scale
        );

        return result(
                true,
                "Battery is " + percentage + "%"
        );
    }

    private JSONObject setVolume(int percentage) {

        if (percentage < 0 || percentage > 100) {
            return result(false, "Invalid volume");
        }

        AudioManager audio = (AudioManager)
                context.getSystemService(
                        Context.AUDIO_SERVICE
                );

        int max = audio.getStreamMaxVolume(
                AudioManager.STREAM_MUSIC
        );

        int volume = Math.round(
                max * percentage / 100f
        );

        audio.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                volume,
                AudioManager.FLAG_SHOW_UI
        );

        int actual = audio.getStreamVolume(
                AudioManager.STREAM_MUSIC
        );

        return result(
                actual == volume,
                "Media volume is " +
                        Math.round(actual * 100f / max) +
                        "%"
        );
    }

    private JSONObject adjustVolume(String direction) {

        AudioManager audio = (AudioManager)
                context.getSystemService(
                        Context.AUDIO_SERVICE
                );

        int adjustment;

        if ("up".equals(direction)) {
            adjustment = AudioManager.ADJUST_RAISE;

        } else if ("down".equals(direction)) {
            adjustment = AudioManager.ADJUST_LOWER;

        } else {
            return result(false, "Invalid direction");
        }

        audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                adjustment,
                AudioManager.FLAG_SHOW_UI
        );

        int current = audio.getStreamVolume(
                AudioManager.STREAM_MUSIC
        );

        int max = audio.getStreamMaxVolume(
                AudioManager.STREAM_MUSIC
        );

        return result(
                true,
                "Media volume is " +
                        Math.round(current * 100f / max) +
                        "%"
        );
    }

    private JSONObject setFlashlight(boolean enabled)
            throws Exception {

        CameraManager manager = (CameraManager)
                context.getSystemService(
                        Context.CAMERA_SERVICE
                );

        for (String id : manager.getCameraIdList()) {

            CameraCharacteristics characteristics =
                    manager.getCameraCharacteristics(id);

            Boolean flash = characteristics.get(
                    CameraCharacteristics.FLASH_INFO_AVAILABLE
            );

            Integer facing = characteristics.get(
                    CameraCharacteristics.LENS_FACING
            );

            if (Boolean.TRUE.equals(flash)
                    && facing != null
                    && facing ==
                    CameraCharacteristics.LENS_FACING_BACK) {

                manager.setTorchMode(id, enabled);

                return result(
                        true,
                        enabled
                                ? "Torch on request accepted"
                                : "Torch off request accepted"
                );
            }
        }

        return result(false, "Flashlight unavailable");
    }

    private JSONObject setBrightness(int percentage) {

        if (percentage < 0 || percentage > 100) {
            return result(false, "Invalid brightness");
        }

        if (!Settings.System.canWrite(context)) {

            return result(
                    false,
                    "Modify system settings permission required"
            );
        }

        int brightness = Math.round(
                percentage * 255f / 100f
        );

        boolean manual = Settings.System.putInt(
                context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        );

        boolean changed = Settings.System.putInt(
                context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS,
                brightness
        );

        return result(
                manual && changed,
                manual && changed
                        ? "Brightness set to " + percentage + "%"
                        : "Brightness change failed"
        );
    }

    private JSONObject setAlarm(
            int hour,
            int minute,
            String label
    ) {

        if (hour < 0 || hour > 23 ||
                minute < 0 || minute > 59) {

            return result(false, "Invalid alarm time");
        }

        Intent intent = new Intent(
                AlarmClock.ACTION_SET_ALARM
        );

        intent.putExtra(AlarmClock.EXTRA_HOUR, hour);
        intent.putExtra(AlarmClock.EXTRA_MINUTES, minute);
        intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
        intent.putExtra(AlarmClock.EXTRA_SKIP_UI, false);

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        try {
            context.startActivity(intent);

            return result(
                    true,
                    "Alarm setup opened; confirmation may be required"
            );

        } catch (ActivityNotFoundException e) {

            return result(false, "Alarm app unavailable");
        }
    }


}