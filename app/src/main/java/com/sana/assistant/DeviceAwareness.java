package com.sana.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;

import org.json.JSONObject;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public class DeviceAwareness {

    private final Context context;

    public DeviceAwareness(Context context) {
        this.context = context;
    }

    private JSONObject result(
            boolean success,
            String message) {

        JSONObject json = new JSONObject();

        try {
            json.put("success", success);
            json.put("message", message);
        } catch (Exception ignored) {
        }

        return json;
    }

    public JSONObject execute(String action) {

        try {

            switch (action) {

                case "get_current_time":
                    return getCurrentTime();

                case "get_current_date":
                    return getCurrentDate();

                case "get_battery_temperature":
                    return getBatteryTemperature();

                case "get_charging_status":
                    return getChargingStatus();

                case "get_storage":
                    return getStorage();

                case "get_volume":
                    return getVolume();

                case "get_brightness":
                    return getBrightness();

                default:
                    return result(
                            false,
                            "Unsupported awareness action"
                    );
            }

        } catch (Exception e) {

            return result(
                    false,
                    "Unable to retrieve information: "
                            + e.getMessage()
            );
        }
    }

    // CURRENT TIME

    private JSONObject getCurrentTime() {

        ZonedDateTime now = ZonedDateTime.now();

        String time = now.format(
                DateTimeFormatter.ofPattern(
                        "hh:mm:ss a",
                        Locale.ENGLISH
                )
        );

        return result(
                true,
                "Current device time is " + time
                        + ". Timezone: " + now.getZone()
        );
    }

    // CURRENT DATE

    private JSONObject getCurrentDate() {

        ZonedDateTime now = ZonedDateTime.now();

        String date = now.format(
                DateTimeFormatter.ofPattern(
                        "EEEE, dd MMMM yyyy",
                        Locale.ENGLISH
                )
        );

        return result(
                true,
                "Current device date is " + date
        );
    }

    // BATTERY INFORMATION

    private Intent getBatteryIntent() {

        return context.registerReceiver(
                null,
                new IntentFilter(
                        Intent.ACTION_BATTERY_CHANGED
                )
        );
    }

    // BATTERY TEMPERATURE

    private JSONObject getBatteryTemperature() {

        Intent battery = getBatteryIntent();

        if (battery == null ||
                !battery.hasExtra(
                        BatteryManager.EXTRA_TEMPERATURE)) {

            return result(
                    false,
                    "Battery temperature unavailable"
            );
        }

        int temperature = battery.getIntExtra(
                BatteryManager.EXTRA_TEMPERATURE,
                0
        );

        float celsius = temperature / 10.0f;

        return result(
                true,
                "Battery temperature is "
                        + celsius + " degrees Celsius"
        );
    }

    // CHARGING STATUS

    private JSONObject getChargingStatus() {

        Intent battery = getBatteryIntent();

        if (battery == null) {

            return result(
                    false,
                    "Charging information unavailable"
            );
        }

        int status = battery.getIntExtra(
                BatteryManager.EXTRA_STATUS,
                BatteryManager.BATTERY_STATUS_UNKNOWN
        );

        int plugged = battery.getIntExtra(
                BatteryManager.EXTRA_PLUGGED,
                -1
        );

        if (status == BatteryManager.BATTERY_STATUS_FULL) {

            return result(
                    true,
                    plugged > 0
                            ? "Battery is full and plugged in"
                            : "Battery is full"
            );
        }

        if (status ==
                BatteryManager.BATTERY_STATUS_CHARGING) {

            return result(
                    true,
                    "Phone is currently charging"
            );
        }

        if (status ==
                BatteryManager.BATTERY_STATUS_UNKNOWN) {

            return result(
                    false,
                    "Charging status is unknown"
            );
        }

        return result(
                true,
                plugged > 0
                        ? "Phone is plugged in but not charging"
                        : "Phone is not charging"
        );
    }

    // INTERNAL STORAGE

    private JSONObject getStorage() {

        StatFs storage = new StatFs(
                Environment.getDataDirectory()
                        .getAbsolutePath()
        );

        long totalBytes = storage.getTotalBytes();

        long availableBytes =
                storage.getAvailableBytes();

        double totalGB =
                totalBytes / 1000000000.0;

        double availableGB =
                availableBytes / 1000000000.0;

        double usedGB =
                totalGB - availableGB;

        String message = String.format(
                Locale.ENGLISH,
                "Internal data storage: %.2f GB total, "
                        + "%.2f GB used, "
                        + "%.2f GB available",
                totalGB,
                usedGB,
                availableGB
        );

        return result(true, message);
    }

    // CURRENT MEDIA VOLUME

    private JSONObject getVolume() {

        AudioManager audio = (AudioManager)
                context.getSystemService(
                        Context.AUDIO_SERVICE
                );

        if (audio == null) {

            return result(
                    false,
                    "Audio service unavailable"
            );
        }

        int current = audio.getStreamVolume(
                AudioManager.STREAM_MUSIC
        );

        int max = audio.getStreamMaxVolume(
                AudioManager.STREAM_MUSIC
        );

        if (max <= 0) {

            return result(
                    false,
                    "Volume information unavailable"
            );
        }

        int percentage = Math.round(
                current * 100f / max
        );

        return result(
                true,
                "Current media volume is "
                        + percentage + "%"
        );
    }

    // CURRENT BRIGHTNESS SETTING

    private JSONObject getBrightness()
            throws Settings.SettingNotFoundException {

        int brightness = Settings.System.getInt(
                context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS
        );

        int mode = Settings.System.getInt(
                context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        );

        int percentage = Math.round(
                brightness * 100f / 255f
        );

        percentage = Math.max(
                0,
                Math.min(100, percentage)
        );

        String brightnessMode =
                mode == Settings.System
                        .SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        ? "Automatic"
                        : "Manual";

        return result(
                true,
                "Stored brightness setting is approximately "
                        + percentage + "%. Mode: "
                        + brightnessMode
        );
    }
}