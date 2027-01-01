package com.sana.assistant;

import android.content.Context;
import android.media.AudioManager;

public final class SanaAudioIntelligence {

    private final AudioManager audioManager;

    public SanaAudioIntelligence(Context context) {
        audioManager = (AudioManager)
                context.getApplicationContext()
                        .getSystemService(Context.AUDIO_SERVICE);
    }

    public boolean isMediaPlaybackActive() {
        return audioManager != null
                && audioManager.isMusicActive();
    }
}