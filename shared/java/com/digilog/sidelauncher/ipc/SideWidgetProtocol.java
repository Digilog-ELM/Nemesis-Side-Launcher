package com.digilog.sidelauncher.ipc;

/**
 * Shared IPC constants between the root SideWidgetDaemon service and the Android overlay app.
 */
public final class SideWidgetProtocol {
    public static final String SOCKET_NAME = "side_launcher_ctl";
    public static final String APP_PACKAGE = "com.digilog.sidelauncher";
    public static final String OVERLAY_SERVICE_COMPONENT = APP_PACKAGE + "/.SideWidgetService";

    public static final String ACTION_SPLIT_VISIBILITY = "com.digilog.sidelauncher.ACTION_SPLIT_VISIBILITY";
    public static final String EXTRA_VISIBLE = "visible";
    public static final String EXTRA_SPLIT_VISIBLE = "split_visible";
    public static final String EXTRA_AA_FOREGROUND = "aa_foreground";
    public static final String EXTRA_CAMERA_ACTIVE = "camera_active";
    public static final String EXTRA_SCREEN_OFF = "screen_off";
    public static final String EXTRA_FG_PACKAGE = "fg_package";

    public static final String ACTION_PREVIEW_SHOW = "com.digilog.sidelauncher.ACTION_PREVIEW_SHOW";
    public static final String ACTION_PREVIEW_HIDE = "com.digilog.sidelauncher.ACTION_PREVIEW_HIDE";
    public static final String ACTION_APPLY_CONFIG = "com.digilog.sidelauncher.ACTION_APPLY_CONFIG";

    public static final String CMD_CLIMATE_TOGGLE = "climate_auto_power_toggle";
    public static final String CMD_AC_TOGGLE = "climate_ac_toggle";
    public static final String CMD_WHEEL_HEAT_TOGGLE = "wheel_heat_toggle";
    public static final String CMD_REAR_DEFROST_TOGGLE = "rear_defrost_toggle";
    public static final String CMD_SEAT_HEAT_DRV_CYCLE = "seat_heat_driver_cycle";
    public static final String CMD_SEAT_HEAT_PASS_CYCLE = "seat_heat_passenger_cycle";
    public static final String CMD_SEAT_VENT_DRV_CYCLE = "seat_vent_driver_cycle";
    public static final String CMD_SEAT_VENT_PASS_CYCLE = "seat_vent_passenger_cycle";
    public static final String CMD_SEAT_HEAT_RL_CYCLE = "seat_heat_rear_left_cycle";
    public static final String CMD_SEAT_HEAT_RR_CYCLE = "seat_heat_rear_right_cycle";
    public static final String CMD_FRONT_DEFROST_TOGGLE = "climate_front_defrost_toggle";
    public static final String CMD_RECIRC_TOGGLE = "climate_recirc_toggle";
    public static final String CMD_DOOR_LOCK_TOGGLE = "door_lock_toggle";

    // Explicit target-state commands (prevent stale-snapshot double-toggle / bounce)
    public static final String CMD_CLIMATE_SET_PREFIX = "climate_set:";
    public static final String CMD_AC_SET_PREFIX = "ac_set:";
    public static final String CMD_WHEEL_HEAT_SET_PREFIX = "wheel_heat_set:";
    public static final String CMD_REAR_DEFROST_SET_PREFIX = "rear_defrost_set:";
    public static final String CMD_SEAT_HEAT_DRV_SET_PREFIX = "seat_heat_driver_set:";
    public static final String CMD_SEAT_HEAT_PASS_SET_PREFIX = "seat_heat_passenger_set:";
    public static final String CMD_SEAT_HEAT_RL_SET_PREFIX = "seat_heat_rear_left_set:";
    public static final String CMD_SEAT_HEAT_RR_SET_PREFIX = "seat_heat_rear_right_set:";
    public static final String CMD_SEAT_VENT_DRV_SET_PREFIX = "seat_vent_driver_set:";
    public static final String CMD_SEAT_VENT_PASS_SET_PREFIX = "seat_vent_passenger_set:";
    public static final String CMD_FRONT_DEFROST_SET_PREFIX = "front_defrost_set:";
    public static final String CMD_RECIRC_SET_PREFIX = "recirc_set:";
    public static final String CMD_DOOR_LOCK_SET_PREFIX = "door_lock_set:";

    // Page 4 media transport commands (handled directly by root daemon without HMG-API)
    public static final String CMD_MEDIA_PREV = "media_prev";
    public static final String CMD_MEDIA_NEXT = "media_next";
    public static final String CMD_MEDIA_AA_PREV = "media_aa_prev";
    public static final String CMD_MEDIA_AA_NEXT = "media_aa_next";
    public static final String CMD_MEDIA_AA_PLAY_PAUSE = "media_aa_play_pause";
    public static final String CMD_MEDIA_AA_PLAY = "media_aa_play";
    public static final String CMD_MEDIA_AA_PAUSE = "media_aa_pause";
    public static final String CMD_MEDIA_PLAY_PAUSE = "media_play_pause";
    public static final String CMD_AUDIO_MUTE_TOGGLE = "volume_mute_toggle";

    // Root helper to copy non-world-readable cover art files to /data/local/tmp (0644)
    public static final String REQ_COPY_ART_PREFIX = "COPY_ART|";

    private SideWidgetProtocol() {
    }
}
