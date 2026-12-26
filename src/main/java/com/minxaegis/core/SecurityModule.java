package com.minxaegis.core;

public interface SecurityModule {
    String getId();

    String getName();

    String getDescription();

    boolean isEnabled();

    void setEnabled(boolean enabled);

    default void onEnable() {
    }

    default void onDisable() {
    }
}
