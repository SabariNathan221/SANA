package com.sana.assistant;

public interface SanaEngineListener {

    void onStatusChanged(String status);

    void onUserTextChanged(String text);

    void onResponseTextChanged(String text);

    void onConversationStateChanged(boolean running);
}